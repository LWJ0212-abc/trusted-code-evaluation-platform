package lwj.code.worker.evaluation.application;

import lwj.code.worker.evaluation.application.inbox.EvaluationTaskReceiver;
import lwj.code.worker.evaluation.application.port.out.WorkerTaskRepository;

import lwj.code.worker.evaluation.api.ServerTaskFactClient;
import lwj.code.worker.evaluation.api.dto.TaskFact;
import lwj.code.worker.evaluation.application.exception.PermanentMessageException;
import lwj.code.worker.evaluation.application.exception.RetryableServerException;
import lwj.code.worker.evaluation.application.runtime.WorkerRecoveryGate;
import lwj.code.worker.evaluation.domain.model.WorkerTask;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedEvent;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedEventValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** 使用独立 MySQL 与 RabbitMQ 容器验证消息监听器的端到端处理。 */
@SpringBootTest(properties = {
        // 普通单测 profile 默认关闭 Listener；本集成测试必须显式启动真实消费者。
        "spring.rabbitmq.listener.simple.auto-startup=true",
        "spring.rabbitmq.listener.simple.retry.enabled=true",
        "spring.rabbitmq.listener.simple.retry.max-retries=2",
        "spring.rabbitmq.listener.simple.retry.initial-interval=100ms",
        "spring.rabbitmq.listener.simple.retry.max-interval=100ms",
        "spring.rabbitmq.listener.simple.retry.multiplier=1.0",
        "spring.rabbitmq.listener.simple.concurrency=3"
})
@Import(EvaluationHandlerRabbitIntegrationTest.RabbitTestTopology.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Testcontainers(disabledWithoutDocker = true)
class EvaluationHandlerRabbitIntegrationTest {
    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(
            DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("worker_test")
            .withUsername("worker_test")
            .withPassword("worker_test")
            .withInitScript("db/worker-integration-schema.sql");

    @Container
    private static final RabbitMQContainer BROKER = new RabbitMQContainer(
            DockerImageName.parse("rabbitmq:4.3-management"));

    private static final String RUN_ID = UUID.randomUUID().toString().replace("-", "");
    private static final String MAIN_QUEUE = "worker.evaluation-requested.integration." + RUN_ID;
    private static final String DLQ = MAIN_QUEUE + ".dlq";
    private static final String DLX = MAIN_QUEUE + ".dlx";
    private static final String DLQ_ROUTING_KEY = MAIN_QUEUE + ".dead";
    private static final String FIXTURE = "/fixtures/events/evaluation-requested.v1.json";

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private RabbitAdmin rabbitAdmin;

    @Autowired
    private RabbitListenerEndpointRegistry listenerRegistry;

    @Autowired
    private CachingConnectionFactory connectionFactory;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${tcep.worker.consumer-name}")
    private String consumerName;

    @Autowired
    private RecordingServerTaskFactClient serverTaskFactClient;

    @Autowired
    private EvaluationTaskReceiver receiver;

    @Autowired
    private WorkerRecoveryGate recoveryGate;

    @Autowired
    private EvaluationRequestedEventValidator eventValidator;

    @MockitoSpyBean
    private WorkerTaskRepository workerTaskRepository;

    private EvaluationRequestedEvent event;

    @BeforeAll
    void openRecoveryGateForMessageIntegrationTests() {
        // 本测试专门验消息消费；恢复闸门行为由独立恢复测试覆盖。
        recoveryGate.open();
    }

    @AfterAll
    void deleteIsolatedRabbitTopology() {
        listenerRegistry.stop();
        rabbitAdmin.deleteQueue(MAIN_QUEUE);
        rabbitAdmin.deleteQueue(DLQ);
        rabbitAdmin.deleteExchange(DLX);
    }

    @DynamicPropertySource
    static void registerListenerQueue(DynamicPropertyRegistry registry) {
        // Spring 在解析数据源自动配置时会立即求值动态属性；先启动容器，避免过早读取未映射的端口。
        MYSQL.start();
        BROKER.start();
        registry.add("tcep.rabbitmq.evaluation-requested-queue", () -> MAIN_QUEUE);
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.rabbitmq.addresses", () -> BROKER.getHost() + ":" + BROKER.getAmqpPort());
        registry.add("spring.rabbitmq.username", BROKER::getAdminUsername);
        registry.add("spring.rabbitmq.password", BROKER::getAdminPassword);
        registry.add("spring.rabbitmq.virtual-host", () -> "/");
    }

    @AfterEach
    void cleanTestRowsAndQueues() {
        if (event != null) {
            jdbcTemplate.update("DELETE FROM worker_task WHERE evaluation_task_id = ? OR source_event_id = ?",
                    event.payload().evaluationTaskId(), event.eventId());
            jdbcTemplate.update("DELETE FROM worker_inbox_event WHERE consumer_name = ? AND event_id = ?",
                    consumerName, event.eventId());
        }
        rabbitAdmin.purgeQueue(MAIN_QUEUE, true);
        rabbitAdmin.purgeQueue(DLQ, true);
    }

    @Test
    void successfulListenerDeliveryPersistsTaskThenAcknowledgesMessage() throws Exception {
        String body = validEvent();
        serverTaskFactClient.respondFor(
                UUID.fromString(event.payload().evaluationTaskId()), id -> taskFact(true));

        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);

        awaitInboxRecord();
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_task WHERE evaluation_task_id = ?",
                Integer.class,
                event.payload().evaluationTaskId()));
        assertNull(rabbitTemplate.receive(MAIN_QUEUE, 250));
        assertNull(rabbitTemplate.receive(DLQ, 250));
        assertEquals(1, serverTaskFactClient.invocationCount(
                UUID.fromString(event.payload().evaluationTaskId())));
    }

    @Test
    void repeatedDeliveryOfSameEventCreatesOnlyOneInboxAndTask() throws Exception {
        String body = validEvent();
        UUID taskId = UUID.fromString(event.payload().evaluationTaskId());
        serverTaskFactClient.respondFor(taskId, id -> taskFact(true));

        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);
        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);

        awaitServerFactCalls(taskId, 2);
        awaitInboxRecord();
        awaitQueueSettled();
        assertEquals(1, countInboxRows(event.eventId()));
        assertEquals(1, countTasks(event.payload().evaluationTaskId()));
        assertEquals(0, rabbitAdmin.getQueueInfo(MAIN_QUEUE).getMessageCount());
        assertEquals(0, rabbitAdmin.getQueueInfo(DLQ).getMessageCount());
    }

    @Test
    void sameEventIdWithDifferentPayloadIsDeadLetteredWithoutReplacingOriginal() throws Exception {
        String originalBody = validEvent();
        UUID taskId = UUID.fromString(event.payload().evaluationTaskId());
        serverTaskFactClient.respondFor(taskId, id -> taskFact(true));
        ObjectNode conflictingEvent = (ObjectNode) objectMapper.readTree(originalBody);
        ((ObjectNode) conflictingEvent.get("payload")).put("batch_id", UUID.randomUUID().toString());
        String conflictingBody = objectMapper.writeValueAsString(conflictingEvent);

        rabbitTemplate.convertAndSend(MAIN_QUEUE, originalBody);
        awaitInboxRecord();
        rabbitTemplate.convertAndSend(MAIN_QUEUE, conflictingBody);

        Message deadLetter = receiveDeadLetterForEvent(event.eventId(), 5_000);
        assertNotNull(deadLetter);
        assertEquals(conflictingBody, new String(deadLetter.getBody(), StandardCharsets.UTF_8));
        assertEquals(1, countInboxRows(event.eventId()));
        assertEquals(1, countTasks(event.payload().evaluationTaskId()));
    }

    @Test
    void serverFactMismatchIsDeadLetteredWithoutWritingInboxOrTask() throws Exception {
        String body = validEvent();
        UUID taskId = UUID.fromString(event.payload().evaluationTaskId());
        serverTaskFactClient.respondFor(taskId, id -> new TaskFact(
                event.payload().evaluationTaskId(),
                UUID.randomUUID().toString(),
                "JAVA",
                event.payload().contentVersion(),
                event.aggregateRevision(),
                "PENDING",
                true));

        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);

        Message deadLetter = receiveDeadLetterForEvent(event.eventId(), 5_000);
        assertNotNull(deadLetter);
        assertEquals(body, new String(deadLetter.getBody(), StandardCharsets.UTF_8));
        assertEquals(1, serverTaskFactClient.invocationCount(taskId));
        assertEquals(0, countInboxRows(event.eventId()));
        assertEquals(0, countTasks(event.payload().evaluationTaskId()));
    }

    @Test
    void workerTaskInsertFailureRollsBackInboxAndDoesNotAcknowledgeMessage() throws Exception {
        String body = validEvent();
        UUID taskId = UUID.fromString(event.payload().evaluationTaskId());
        UUID conflictingTaskId = UUID.randomUUID();
        Instant now = Instant.now();
        workerTaskRepository.insert(new WorkerTask(
                UUID.randomUUID(), conflictingTaskId, UUID.randomUUID(), UUID.randomUUID(), null,
                UUID.fromString(event.eventId()), 0L, WorkerTask.Status.RECEIVED,
                now, now, now, 0L));
        serverTaskFactClient.respondFor(taskId, id -> taskFact(true));

        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);

        Message deadLetter = receiveDeadLetterForEvent(event.eventId(), 5_000);
        assertNotNull(deadLetter);
        assertEquals(0, countInboxRows(event.eventId()), "Inbox insert must roll back with task insert");
        assertEquals(0, countTasks(event.payload().evaluationTaskId()));
        assertEquals(1, countTasks(conflictingTaskId.toString()));
    }

    @Test
    void transientDatabaseFailureDuringTaskInsertRollsBackAndRetries() throws Exception {
        String body = validEvent();
        UUID taskId = UUID.fromString(event.payload().evaluationTaskId());
        serverTaskFactClient.respondFor(taskId, id -> taskFact(true));
        doThrow(new org.springframework.dao.TransientDataAccessResourceException(
                "simulated database connection interruption"))
                .when(workerTaskRepository).insert(any(WorkerTask.class));

        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);

        Message deadLetter = receiveDeadLetterForEvent(event.eventId(), 10_000);
        assertNotNull(deadLetter);
        assertEquals(body, new String(deadLetter.getBody(), StandardCharsets.UTF_8));
        assertEquals(3, serverTaskFactClient.invocationCount(taskId));
        verify(workerTaskRepository, times(3)).insert(any(WorkerTask.class));
        assertEquals(0, countInboxRows(event.eventId()),
                "failed transaction must roll back the previously inserted Inbox row");
        assertEquals(0, countTasks(event.payload().evaluationTaskId()));
    }

    @Test
    void redeliveryAfterCommitBeforeAckIsIdempotent() throws Exception {
        String body = validEvent();
        UUID taskId = UUID.fromString(event.payload().evaluationTaskId());
        serverTaskFactClient.respondFor(taskId, id -> taskFact(true));

        // Model a consumer crash after the local transaction committed but before RabbitMQ ACK.
        receiver.receive(event, eventValidator.validate(body).payloadSha256(), "JAVA");
        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);

        awaitServerFactCalls(taskId, 1);
        assertEquals(1, countInboxRows(event.eventId()));
        assertEquals(1, countTasks(event.payload().evaluationTaskId()));
        assertEquals(0, rabbitAdmin.getQueueInfo(MAIN_QUEUE).getMessageCount());
        assertEquals(0, rabbitAdmin.getQueueInfo(DLQ).getMessageCount());
    }

    @Test
    void durableQueuedMessageSurvivesRabbitConnectionReset() throws Exception {
        String recoveryQueue = MAIN_QUEUE + ".recovery";
        rabbitAdmin.declareQueue(QueueBuilder.durable(recoveryQueue).build());
        String body = "durable recovery probe";
        try {
            rabbitTemplate.convertAndSend("", recoveryQueue, body, message -> {
                message.getMessageProperties().setDeliveryMode(org.springframework.amqp.core.MessageDeliveryMode.PERSISTENT);
                return message;
            });
            assertEquals(1, rabbitAdmin.getQueueInfo(recoveryQueue).getMessageCount());
            connectionFactory.resetConnection();
            Message recovered = rabbitTemplate.receive(recoveryQueue, 5_000);
            assertNotNull(recovered);
            assertEquals(body, new String(recovered.getBody(), StandardCharsets.UTF_8));
        } finally {
            rabbitAdmin.deleteQueue(recoveryQueue);
        }
    }

    @Test
    void concurrentDuplicateDeliveriesCreateOneTaskAndNoDeadLetters() throws Exception {
        String body = validEvent();
        UUID taskId = UUID.fromString(event.payload().evaluationTaskId());
        CountDownLatch firstThreeFactRequests = new CountDownLatch(3);
        CountDownLatch releaseFirstThree = new CountDownLatch(1);
        serverTaskFactClient.respondFor(taskId, id -> {
            firstThreeFactRequests.countDown();
            try {
                if (!releaseFirstThree.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Concurrent delivery barrier timed out");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for concurrent deliveries", e);
            }
            return taskFact(true);
        });

        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);
        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);
        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);
        assertTrue(firstThreeFactRequests.await(5, TimeUnit.SECONDS),
                "three listener consumers should enter fact verification concurrently");
        releaseFirstThree.countDown();

        awaitServerFactCalls(taskId, 3);
        awaitInboxRecord();
        awaitQueueSettled();
        assertEquals(1, countInboxRows(event.eventId()));
        assertEquals(1, countTasks(event.payload().evaluationTaskId()));
        assertEquals(0, rabbitAdmin.getQueueInfo(MAIN_QUEUE).getMessageCount());
        assertEquals(0, rabbitAdmin.getQueueInfo(DLQ).getMessageCount());
    }

    @Test
    void permanentServerNotFoundIsDeadLetteredWithoutRetry() throws Exception {
        String body = validEvent();
        serverTaskFactClient.respondFor(UUID.fromString(event.payload().evaluationTaskId()), id -> {
            throw new PermanentMessageException("task not found", null);
        });

        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);

        Message deadLetter = receiveDeadLetterForEvent(event.eventId(), 5_000);
        assertNotNull(deadLetter);
        assertEquals(body, new String(deadLetter.getBody(), StandardCharsets.UTF_8));
        // Server 404 occurs before EvaluationTaskReceiver writes the Inbox row.
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_inbox_event WHERE consumer_name = ? AND event_id = ?",
                Integer.class,
                consumerName,
                event.eventId()));
        assertEquals(1, serverTaskFactClient.invocationCount(
                UUID.fromString(event.payload().evaluationTaskId())));
    }

    @Test
    void retryableServerFailureIsRetriedThenDeadLetteredAfterConfiguredLimit() throws Exception {
        String body = validEvent();
        serverTaskFactClient.respondFor(UUID.fromString(event.payload().evaluationTaskId()), id -> {
            throw new RetryableServerException("server unavailable", null);
        });

        rabbitTemplate.convertAndSend(MAIN_QUEUE, body);

        Message deadLetter = receiveDeadLetterForEvent(event.eventId(), 10_000);
        assertNotNull(deadLetter, "retry-exhausted message should reach the DLQ; mainQueue="
                + rabbitAdmin.getQueueInfo(MAIN_QUEUE).getMessageCount()
                + ", dlq=" + rabbitAdmin.getQueueInfo(DLQ).getMessageCount()
                + ", calls=" + serverTaskFactClient.invocationCount(
                UUID.fromString(event.payload().evaluationTaskId())));
        assertEquals(body, new String(deadLetter.getBody(), StandardCharsets.UTF_8));
        assertEquals(3, serverTaskFactClient.invocationCount(
                UUID.fromString(event.payload().evaluationTaskId())));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_inbox_event WHERE consumer_name = ? AND event_id = ?",
                Integer.class,
                consumerName,
                event.eventId()));
    }

    private String validEvent() throws IOException {
        try (var stream = getClass().getResourceAsStream(FIXTURE)) {
            if (stream == null) throw new IOException("evaluation.requested fixture is missing");
            ObjectNode root = (ObjectNode) objectMapper.readTree(stream);
            String taskId = UUID.randomUUID().toString();
            root.put("event_id", UUID.randomUUID().toString());
            root.put("aggregate_id", taskId);
            ObjectNode payload = (ObjectNode) root.get("payload");
            payload.put("evaluation_task_id", taskId);
            payload.put("submission_id", UUID.randomUUID().toString());
            payload.put("content_version", UUID.randomUUID().toString());
            event = objectMapper.treeToValue(root, EvaluationRequestedEvent.class);
            return objectMapper.writeValueAsString(root);
        }
    }

    private TaskFact taskFact(boolean receivable) {
        return new TaskFact(
                event.payload().evaluationTaskId(),
                event.payload().submissionId(),
                "JAVA",
                event.payload().contentVersion(),
                event.aggregateRevision(),
                "PENDING",
                receivable
        );
    }

    private void awaitInboxRecord() throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_inbox_event WHERE consumer_name = ? AND event_id = ?",
                    Integer.class,
                    consumerName,
                    event.eventId());
            if (count != null && count == 1) return;
            Thread.sleep(25);
        }
        throw new AssertionError("Listener did not persist Inbox event before timeout");
    }

    private void awaitServerFactCalls(UUID taskId, int expectedCalls) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (serverTaskFactClient.invocationCount(taskId) >= expectedCalls) return;
            Thread.sleep(25);
        }
        throw new AssertionError("Expected at least " + expectedCalls + " task fact calls, got "
                + serverTaskFactClient.invocationCount(taskId));
    }

    private void awaitQueueSettled() throws InterruptedException {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (rabbitAdmin.getQueueInfo(MAIN_QUEUE).getMessageCount() == 0) {
                Thread.sleep(300);
                if (rabbitAdmin.getQueueInfo(MAIN_QUEUE).getMessageCount() == 0) return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Listener queue did not settle before timeout");
    }

    private int countInboxRows(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_inbox_event WHERE consumer_name = ? AND event_id = ?",
                Integer.class,
                consumerName,
                eventId);
    }

    private int countTasks(String evaluationTaskId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_task WHERE evaluation_task_id = ?",
                Integer.class,
                evaluationTaskId);
    }

    private Message receiveDeadLetterForEvent(String eventId, long timeoutMillis) throws Exception {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        List<String> receivedBodies = new ArrayList<>();
        while (System.nanoTime() < deadline) {
            Message message = rabbitTemplate.receive(DLQ, 200);
            if (message == null) continue;
            String receivedBody = new String(message.getBody(), StandardCharsets.UTF_8);
            if (receivedBody.contains(eventId)) return message;
            receivedBodies.add(receivedBody);
        }
        if (!receivedBodies.isEmpty()) {
            throw new AssertionError("DLQ had messages for other events: " + receivedBodies);
        }
        return null;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RabbitTestTopology {
        @Bean
        @Primary
        RecordingServerTaskFactClient recordingServerTaskFactClient() {
            return new RecordingServerTaskFactClient();
        }

        @Bean
        TopicExchange integrationDeadLetterExchange() {
            return new TopicExchange(DLX, true, false);
        }

        @Bean
        Queue integrationQueue() {
            return QueueBuilder.durable(MAIN_QUEUE)
                    .withArgument("x-dead-letter-exchange", DLX)
                    .withArgument("x-dead-letter-routing-key", DLQ_ROUTING_KEY)
                    .build();
        }

        @Bean
        Queue integrationDlq() {
            return QueueBuilder.durable(DLQ).build();
        }

        @Bean
        Binding integrationDlqBinding(Queue integrationDlq, TopicExchange integrationDeadLetterExchange) {
            return BindingBuilder.bind(integrationDlq)
                    .to(integrationDeadLetterExchange)
                    .with(DLQ_ROUTING_KEY);
        }
    }

    static class RecordingServerTaskFactClient extends ServerTaskFactClient {
        private final ConcurrentHashMap<UUID, Function<UUID, TaskFact>> behaviors =
                new ConcurrentHashMap<>();
        private final ConcurrentHashMap<UUID, AtomicInteger> invocations =
                new ConcurrentHashMap<>();

        RecordingServerTaskFactClient() {
            super(null, null);
        }

        @Override
        public TaskFact fetchTaskFact(UUID evaluationTaskId) {
            invocations.computeIfAbsent(evaluationTaskId, ignored -> new AtomicInteger())
                    .incrementAndGet();
            Function<UUID, TaskFact> behavior = behaviors.get(evaluationTaskId);
            if (behavior == null) throw new IllegalStateException("No test response configured");
            return behavior.apply(evaluationTaskId);
        }

        void respondFor(UUID taskId, Function<UUID, TaskFact> behavior) {
            behaviors.put(taskId, behavior);
        }

        int invocationCount(UUID taskId) {
            AtomicInteger count = invocations.get(taskId);
            return count == null ? 0 : count.get();
        }
    }
}

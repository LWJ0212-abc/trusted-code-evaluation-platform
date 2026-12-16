package lwj.code.worker.evaluation.application;

import lwj.code.worker.evaluation.application.inbox.EvaluationTaskReceiver;
import lwj.code.worker.evaluation.application.port.out.InboxEventRepository;
import lwj.code.worker.evaluation.application.port.out.WorkerTaskRepository;

import lwj.code.worker.evaluation.application.inbox.EvaluationTaskReceiver.ReceiveResult;
import lwj.code.worker.evaluation.application.exception.InboxEventConflictException;
import lwj.code.worker.evaluation.domain.model.WorkerTask;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the MyBatis repositories and receiver transaction against the configured Worker database. */
@SpringBootTest(properties = "spring.rabbitmq.listener.simple.auto-startup=false")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers(disabledWithoutDocker = true)
class EvaluationTaskReceiverPersistenceTest {
    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(
            DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("worker_test")
            .withUsername("worker_test")
            .withPassword("worker_test")
            .withInitScript("db/worker-integration-schema.sql");

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    private static final String PAYLOAD_HASH_A = "a".repeat(64);
    private static final String PAYLOAD_HASH_B = "b".repeat(64);

    @Autowired
    private EvaluationTaskReceiver receiver;

    @Autowired
    private InboxEventRepository inboxEventRepository;

    @Autowired
    private WorkerTaskRepository workerTaskRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${tcep.worker.consumer-name}")
    private String consumerName;

    private final List<EvaluationRequestedEvent> testEvents = new ArrayList<>();
    private final List<UUID> extraTaskIds = new ArrayList<>();

    @AfterEach
    void removeOnlyRowsCreatedByThisTest() {
        for (EvaluationRequestedEvent event : testEvents) {
            jdbcTemplate.update("DELETE FROM worker_task WHERE evaluation_task_id = ? OR source_event_id = ?",
                    event.payload().evaluationTaskId(), event.eventId());
            jdbcTemplate.update("DELETE FROM worker_inbox_event WHERE consumer_name = ? AND event_id = ?",
                    consumerName, event.eventId());
        }
        for (UUID evaluationTaskId : extraTaskIds) {
            jdbcTemplate.update("DELETE FROM worker_task WHERE evaluation_task_id = ?",
                    evaluationTaskId.toString());
        }
    }

    @Test
    void persistsInboxAndTaskAndTreatsSameEventAndPayloadAsDuplicate() {
        EvaluationRequestedEvent event = newEvent();

        assertEquals(ReceiveResult.RECEIVED, receiver.receive(event, PAYLOAD_HASH_A, "CPP"));
        assertEquals(ReceiveResult.DUPLICATE_EVENT, receiver.receive(event, PAYLOAD_HASH_A, "CPP"));

        assertTrue(inboxEventRepository.findByConsumerAndEventId(consumerName, event.eventId()).isPresent());
        WorkerTask task = workerTaskRepository.findByEvaluationTaskId(
                event.payload().evaluationTaskId()).orElseThrow();
        assertEquals(UUID.fromString(event.payload().submissionId()), task.submissionId());
        assertEquals(UUID.fromString(event.payload().contentVersion()), task.contentVersion());
        assertEquals(WorkerTask.Status.RECEIVED, task.status());
        assertEquals("CPP", task.language());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_task WHERE evaluation_task_id = ?",
                Integer.class,
                event.payload().evaluationTaskId()));
    }

    @Test
    void rejectsSameEventIdWithDifferentPayloadHashWithoutReplacingInboxFact() {
        EvaluationRequestedEvent event = newEvent();
        receiver.receive(event, PAYLOAD_HASH_A, "JAVA");

        assertThrows(InboxEventConflictException.class,
                () -> receiver.receive(event, PAYLOAD_HASH_B, "JAVA"));

        assertEquals(PAYLOAD_HASH_A,
                inboxEventRepository.findByConsumerAndEventId(consumerName, event.eventId())
                        .orElseThrow().payloadSha256());
    }

    @Test
    void rollsBackInboxInsertWhenWorkerTaskInsertViolatesUniqueSourceEventConstraint() {
        EvaluationRequestedEvent event = newEvent();
        UUID conflictingEvaluationTaskId = UUID.randomUUID();
        extraTaskIds.add(conflictingEvaluationTaskId);
        Instant now = Instant.now();
        workerTaskRepository.insert(new WorkerTask(
                UUID.randomUUID(),
                conflictingEvaluationTaskId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                UUID.fromString(event.eventId()),
                7L,
                WorkerTask.Status.RECEIVED,
                now,
                now,
                now,
                0L
        ));

        assertThrows(DuplicateKeyException.class,
                () -> receiver.receive(event, PAYLOAD_HASH_A, "JAVA"));

        assertFalse(inboxEventRepository.findByConsumerAndEventId(consumerName, event.eventId()).isPresent());
    }

    private EvaluationRequestedEvent newEvent() {
        String taskId = UUID.randomUUID().toString();
        EvaluationRequestedEvent event = new EvaluationRequestedEvent(
                UUID.randomUUID().toString(),
                "evaluation.requested",
                1,
                "2026-12-09T00:00:00Z",
                taskId,
                "7",
                "test-trace",
                new lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedPayload(
                        UUID.randomUUID().toString(),
                        taskId,
                        UUID.randomUUID().toString(),
                        null
                )
        );
        testEvents.add(event);
        return event;
    }
}

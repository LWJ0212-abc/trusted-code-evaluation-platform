package lwj.code.server.outbox.infrastructure.messaging;

import com.rabbitmq.client.GetResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@Testcontainers(disabledWithoutDocker = true)
class RabbitTopologyIntegrationTest {

    private static final String EVENTS_EXCHANGE = "evaluation.events";
    private static final String DEAD_LETTER_EXCHANGE = "evaluation.events.dlx";
    private static final String REQUESTED_QUEUE = "evaluation.requested.v1";
    private static final String REQUESTED_DLQ = "evaluation.requested.v1.dlq";
    private static final String REQUESTED_ROUTING_KEY = "evaluation.requested";

    @Container
    static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:4.3-management");

    private static CachingConnectionFactory connectionFactory;
    private static RabbitTemplate rabbitTemplate;
    private static RabbitAdmin rabbitAdmin;

    @BeforeAll
    static void declareTopology() {
        connectionFactory = new CachingConnectionFactory(RABBITMQ.getHost(), RABBITMQ.getAmqpPort());
        connectionFactory.setUsername(RABBITMQ.getAdminUsername());
        connectionFactory.setPassword(RABBITMQ.getAdminPassword());
        rabbitTemplate = new RabbitTemplate(connectionFactory);
        rabbitAdmin = new RabbitAdmin(connectionFactory);

        RabbitTopologyConfiguration configuration = new RabbitTopologyConfiguration();
        TopicExchange eventsExchange = configuration.evaluationEventsExchange();
        TopicExchange deadLetterExchange = configuration.evaluationDeadLetterExchange();
        Queue requestedQueue = configuration.evaluationRequestedQueue();
        Queue requestedDlq = configuration.evaluationRequestedDlq();
        rabbitAdmin.declareExchange(eventsExchange);
        rabbitAdmin.declareExchange(deadLetterExchange);
        rabbitAdmin.declareQueue(requestedQueue);
        rabbitAdmin.declareQueue(requestedDlq);
        rabbitAdmin.declareBinding(configuration.evaluationRequestedBinding(requestedQueue, eventsExchange));
        rabbitAdmin.declareBinding(configuration.evaluationRequestedDlqBinding(requestedDlq, deadLetterExchange));
    }

    @AfterAll
    static void closeConnection() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void routesPersistentRequestedMessageToMainQueue() {
        rabbitAdmin.purgeQueue(REQUESTED_QUEUE, true);
        rabbitAdmin.purgeQueue(REQUESTED_DLQ, true);

        String body = "{\"event_id\":\"event-1\"}";
        rabbitTemplate.convertAndSend(EVENTS_EXCHANGE, REQUESTED_ROUTING_KEY, body, message -> {
            message.getMessageProperties().setMessageId("event-1");
            message.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            return message;
        });

        Message received = rabbitTemplate.receive(REQUESTED_QUEUE, 5_000);
        assertNotNull(received);
        assertEquals(body, new String(received.getBody(), StandardCharsets.UTF_8));
        assertEquals("event-1", received.getMessageProperties().getMessageId());
        assertEquals(MessageDeliveryMode.PERSISTENT, received.getMessageProperties().getReceivedDeliveryMode());
        assertEquals(0L, ((Number) rabbitAdmin.getQueueProperties(REQUESTED_DLQ)
                .get(RabbitAdmin.QUEUE_MESSAGE_COUNT)).longValue());
    }

    @Test
    void rejectedMainQueueMessageIsDeadLettered() {
        rabbitAdmin.purgeQueue(REQUESTED_QUEUE, true);
        rabbitAdmin.purgeQueue(REQUESTED_DLQ, true);

        rabbitTemplate.convertAndSend(EVENTS_EXCHANGE, REQUESTED_ROUTING_KEY, "dead-letter-me");
        rabbitTemplate.execute(channel -> {
            GetResponse response = channel.basicGet(REQUESTED_QUEUE, false);
            assertNotNull(response);
            channel.basicReject(response.getEnvelope().getDeliveryTag(), false);
            return null;
        });

        Message deadLetter = rabbitTemplate.receive(REQUESTED_DLQ, 5_000);
        assertNotNull(deadLetter);
        assertEquals("dead-letter-me", new String(deadLetter.getBody(), StandardCharsets.UTF_8));
    }
}

package lwj.code.server.outbox.infrastructure.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RabbitTopologyConfigurationTest {

    private static final String EVENTS_EXCHANGE = "evaluation.events";
    private static final String DEAD_LETTER_EXCHANGE = "evaluation.events.dlx";
    private static final String REQUESTED_QUEUE = "evaluation.requested.v1";
    private static final String REQUESTED_DLQ = "evaluation.requested.v1.dlq";
    private static final String REQUESTED_ROUTING_KEY = "evaluation.requested";
    private static final String REQUESTED_DEAD_ROUTING_KEY = "evaluation.requested.dead";

    private final RabbitTopologyConfiguration configuration = new RabbitTopologyConfiguration();

    @Test
    void declaresDurableTopicExchanges() {
        TopicExchange exchange = configuration.evaluationEventsExchange();
        TopicExchange deadLetterExchange = configuration.evaluationDeadLetterExchange();

        assertEquals(EVENTS_EXCHANGE, exchange.getName());
        assertEquals("topic", exchange.getType());
        assertTrue(exchange.isDurable());
        assertEquals(DEAD_LETTER_EXCHANGE, deadLetterExchange.getName());
        assertTrue(deadLetterExchange.isDurable());
    }

    @Test
    void declaresDurableQueuesWithDeadLetterConfiguration() {
        Queue queue = configuration.evaluationRequestedQueue();
        Queue dlq = configuration.evaluationRequestedDlq();

        assertEquals(REQUESTED_QUEUE, queue.getName());
        assertTrue(queue.isDurable());
        assertEquals(DEAD_LETTER_EXCHANGE, queue.getArguments().get("x-dead-letter-exchange"));
        assertEquals(REQUESTED_DEAD_ROUTING_KEY, queue.getArguments().get("x-dead-letter-routing-key"));
        assertEquals(REQUESTED_DLQ, dlq.getName());
        assertTrue(dlq.isDurable());
    }

    @Test
    void bindsQueuesToExpectedExchangesAndRoutingKeys() {
        Binding requestedBinding = configuration.evaluationRequestedBinding(
                configuration.evaluationRequestedQueue(), configuration.evaluationEventsExchange());
        Binding dlqBinding = configuration.evaluationRequestedDlqBinding(
                configuration.evaluationRequestedDlq(), configuration.evaluationDeadLetterExchange());

        assertEquals(EVENTS_EXCHANGE, requestedBinding.getExchange());
        assertEquals(REQUESTED_QUEUE, requestedBinding.getDestination());
        assertEquals(REQUESTED_ROUTING_KEY, requestedBinding.getRoutingKey());
        assertEquals(DEAD_LETTER_EXCHANGE, dlqBinding.getExchange());
        assertEquals(REQUESTED_DLQ, dlqBinding.getDestination());
        assertEquals(REQUESTED_DEAD_ROUTING_KEY, dlqBinding.getRoutingKey());
    }
}

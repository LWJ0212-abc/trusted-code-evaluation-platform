package lwj.code.worker.evaluation.infrastructure.messaging;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/** Verifies RabbitMQ disk recovery using a disposable broker container. */
@Testcontainers(disabledWithoutDocker = true)
class RabbitMqBrokerRestartRecoveryTest {
    private static final String QUEUE = "worker-stage5-restart-recovery";
    private static final byte[] BODY = "persistent-event-after-broker-restart"
            .getBytes(StandardCharsets.UTF_8);

    @Container
    private static final RabbitMQContainer BROKER = new RabbitMQContainer(
            DockerImageName.parse("rabbitmq:4.3-management"));

    @Test
    void persistentMessageRemainsAvailableAfterBrokerProcessRestart() throws Exception {
        ConnectionFactory connectionFactory = connectionFactory();
        try (Connection connection = connectionFactory.newConnection();
             Channel channel = connection.createChannel()) {
            channel.queueDeclare(QUEUE, true, false, false, Map.of("x-queue-type", "classic"));
            channel.basicPublish("", QUEUE,
                    new AMQP.BasicProperties.Builder().deliveryMode(2).build(), BODY);
        }

        // Restart the RabbitMQ application in the same container so the test
        // exercises broker disk recovery without invalidating Docker's mapped port.
        BROKER.execInContainer("rabbitmqctl", "stop_app");
        BROKER.execInContainer("rabbitmqctl", "start_app");

        assertPersistentMessageCanBeRead(connectionFactory);
    }

    private static ConnectionFactory connectionFactory() {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(BROKER.getHost());
        factory.setPort(BROKER.getAmqpPort());
        factory.setUsername(BROKER.getAdminUsername());
        factory.setPassword(BROKER.getAdminPassword());
        factory.setConnectionTimeout(2_000);
        return factory;
    }

    private static void assertPersistentMessageCanBeRead(ConnectionFactory connectionFactory)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        Exception lastConnectionFailure = null;
        while (System.nanoTime() < deadline) {
            try (Connection connection = connectionFactory.newConnection();
                 Channel channel = connection.createChannel()) {
                GetResponse response = channel.basicGet(QUEUE, true);
                if (response != null) {
                    assertArrayEquals(BODY, response.getBody());
                    return;
                }
            } catch (IOException | java.util.concurrent.TimeoutException connectionFailure) {
                lastConnectionFailure = connectionFailure;
            }
            Thread.sleep(250);
        }
        AssertionError failure = new AssertionError(
                "Persistent message was unavailable after RabbitMQ restarted");
        if (lastConnectionFailure != null) failure.initCause(lastConnectionFailure);
        throw failure;
    }
}

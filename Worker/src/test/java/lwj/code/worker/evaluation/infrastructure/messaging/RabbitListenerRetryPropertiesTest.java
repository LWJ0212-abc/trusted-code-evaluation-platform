package lwj.code.worker.evaluation.infrastructure.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.boot.amqp.autoconfigure.RabbitProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RabbitListenerRetryPropertiesTest {


    @Test
    void bindsBoundedListenerRetryAndRejectsAfterRetryExhaustion() throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        var yamlSources = new YamlPropertySourceLoader()
                .load("worker-application", new ClassPathResource("application.yaml"));
        yamlSources.forEach(environment.getPropertySources()::addFirst);

        RabbitProperties rabbitProperties = Binder.get(environment)
                .bind("spring.rabbitmq", Bindable.of(RabbitProperties.class))
                .orElseThrow(() -> new IllegalStateException("spring.rabbitmq properties were not bound"));
        RabbitProperties.SimpleContainer listener = rabbitProperties.getListener().getSimple();
        RabbitProperties.ListenerRetry retry = listener.getRetry();

        assertEquals(AcknowledgeMode.MANUAL, listener.getAcknowledgeMode());
        assertTrue(retry.isEnabled());
        assertEquals(4L, retry.getMaxRetries());
        assertEquals(1000L, retry.getInitialInterval().toMillis());
        assertEquals(2.0, retry.getMultiplier());
        assertEquals(10000L, retry.getMaxInterval().toMillis());
        assertFalse(listener.getDefaultRequeueRejected());
    }
}

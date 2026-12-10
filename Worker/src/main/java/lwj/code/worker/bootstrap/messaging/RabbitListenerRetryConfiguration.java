package lwj.code.worker.bootstrap.messaging;

import lwj.code.worker.evaluation.application.exception.RetryableServerException;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.boot.amqp.autoconfigure.RabbitListenerRetrySettingsCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.TransientDataAccessException;

/** Restricts listener retries to transient failures when Spring Boot retry is enabled. */
@Configuration(proxyBeanMethods = false)
public class RabbitListenerRetryConfiguration {

    @Bean
    RabbitListenerRetrySettingsCustomizer retryOnlyTransientServerFailures() {
        return settings -> settings.setExceptionPredicate(
                failure -> hasCause(failure, RetryableServerException.class)
                        || hasCause(failure, TransientDataAccessException.class));
    }

    private static boolean hasCause(Throwable failure, Class<? extends Throwable> expectedType) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (expectedType.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }

    @Bean
    MessageRecoverer rejectAfterRetryExhausted(){
        return ((message, cause) -> {
            throw new AmqpRejectAndDontRequeueException("Listener重试已经耗尽",true,cause);
        });
    }
}

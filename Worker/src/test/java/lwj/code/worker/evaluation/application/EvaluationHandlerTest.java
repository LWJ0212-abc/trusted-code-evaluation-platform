package lwj.code.worker.evaluation.application;

import lwj.code.worker.evaluation.application.inbox.EvaluationHandler;
import lwj.code.worker.evaluation.application.inbox.EvaluationTaskReceiver;
import lwj.code.worker.evaluation.application.runtime.WorkerRecoveryGate;

import com.rabbitmq.client.Channel;
import lwj.code.worker.evaluation.api.ServerTaskFactClient;
import lwj.code.worker.evaluation.api.dto.TaskFact;
import lwj.code.worker.evaluation.application.exception.PermanentMessageException;
import lwj.code.worker.evaluation.application.exception.RetryableServerException;
import lwj.code.worker.evaluation.application.exception.ServerAuthenticationException;
import lwj.code.worker.evaluation.domain.ValidationResult;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedEvent;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedEventValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.mockito.InOrder;

class EvaluationHandlerTest {
    private static final String EVENT_FIXTURE = "src/test/resources/fixtures/events/evaluation-requested.v1.json";

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final EvaluationRequestedEventValidator validator =
            new EvaluationRequestedEventValidator(objectMapper);
    private final ServerTaskFactClient serverTaskFactClient = mock(ServerTaskFactClient.class);
    private final EvaluationTaskReceiver receiver = mock(EvaluationTaskReceiver.class);
    private final Channel channel = mock(Channel.class);
    private final WorkerRecoveryGate recoveryGate = readyGate();
    private final EvaluationHandler handler = new EvaluationHandler(validator, serverTaskFactClient, receiver, recoveryGate);

    private static WorkerRecoveryGate readyGate() {
        WorkerRecoveryGate gate = new WorkerRecoveryGate();
        gate.open();
        return gate;
    }

    private String rawEvent;
    private EvaluationRequestedEvent event;

    @BeforeEach
    void loadValidEventFixture() throws IOException {
        rawEvent = Files.readString(Path.of(EVENT_FIXTURE));
        event = validator.validate(rawEvent).event();
    }

    @Test
    void returnsNormallyOnlyAfterServerFactMatchesAndLocalReceiveReturns() throws IOException {
        when(serverTaskFactClient.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId())))
                .thenReturn(taskFact("PENDING", true));

        handler.handleEvaluationTask(message(rawEvent), channel);

        InOrder order = inOrder(receiver, channel);
        order.verify(receiver).receive(any(EvaluationRequestedEvent.class), any(String.class), any(String.class),
                any(String.class), any(Long.class));
        order.verify(channel).basicAck(42L, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void passesServerLanguageFactToReceiverAsAuthority() throws IOException {
        when(serverTaskFactClient.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId())))
                .thenReturn(new TaskFact(event.payload().evaluationTaskId(), event.payload().submissionId(),
                        "CPP", event.payload().contentVersion(), event.aggregateRevision(), "PENDING", true));

        handler.handleEvaluationTask(message(rawEvent), channel);

        verify(receiver).receive(any(EvaluationRequestedEvent.class), any(String.class), eq("CPP"),
                eq("0".repeat(64)), eq(0L));
    }

    @Test
    void doesNotAcknowledgeWhenLocalReceiveFails() throws IOException {
        when(serverTaskFactClient.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId())))
                .thenReturn(taskFact("PENDING", true));
        when(receiver.receive(any(EvaluationRequestedEvent.class), any(String.class), any(String.class), any(String.class), any(Long.class)))
                .thenThrow(new IllegalStateException("worker database unavailable"));

        assertThrows(IllegalStateException.class,
                () -> handler.handleEvaluationTask(message(rawEvent), channel));

        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void rejectsTaskWhoseServerStatusIsNotPending() throws IOException {
        when(serverTaskFactClient.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId())))
                .thenReturn(taskFact("RUNNING", true));

        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> handler.handleEvaluationTask(message(rawEvent), channel));

        verify(receiver, never()).receive(any(EvaluationRequestedEvent.class), any(String.class), any(String.class));
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void rejectsNonReceivableTaskWithoutRegisteringIt() throws IOException {
        when(serverTaskFactClient.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId())))
                .thenReturn(taskFact("PENDING", false));

        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> handler.handleEvaluationTask(message(rawEvent), channel));

        verify(receiver, never()).receive(any(EvaluationRequestedEvent.class), any(String.class), any(String.class));
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void rejectsUnsupportedAuthoritativeLanguageWithoutReadingLanguageFromEvent() throws IOException {
        when(serverTaskFactClient.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId())))
                .thenReturn(new TaskFact(event.payload().evaluationTaskId(), event.payload().submissionId(),
                        "RUBY", event.payload().contentVersion(), event.aggregateRevision(), "PENDING", true));

        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> handler.handleEvaluationTask(message(rawEvent), channel));
        verifyNoInteractions(receiver);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    @Test
    void sendsUnknownTaskToDeadLetterQueue() throws IOException {
        when(serverTaskFactClient.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId())))
                .thenThrow(new PermanentMessageException("task not found", null));

        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> handler.handleEvaluationTask(message(rawEvent), channel));

        verifyNoInteractions(receiver);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void propagatesTemporaryServerFailureForListenerRetryWithoutAcknowledging() throws IOException {
        RetryableServerException failure = new RetryableServerException("server unavailable", null);
        when(serverTaskFactClient.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId())))
                .thenThrow(failure);

        RetryableServerException thrown = assertThrows(RetryableServerException.class,
                () -> handler.handleEvaluationTask(message(rawEvent), channel));

        org.junit.jupiter.api.Assertions.assertSame(failure, thrown);
        verifyNoInteractions(receiver);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void sendsAuthenticationFailureToDeadLetterQueue() throws IOException {
        when(serverTaskFactClient.fetchTaskFact(UUID.fromString(event.payload().evaluationTaskId())))
                .thenThrow(new ServerAuthenticationException("forbidden", null));

        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> handler.handleEvaluationTask(message(rawEvent), channel));

        verifyNoInteractions(receiver);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void sendsInvalidContractToDeadLetterQueueBeforeCallingServer() throws IOException {
        String invalidEvent = rawEvent.replace("evaluation.requested", "unsupported.event");

        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> handler.handleEvaluationTask(message(invalidEvent), channel));

        verifyNoInteractions(serverTaskFactClient, receiver);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    private TaskFact taskFact(String status, boolean receivable) {
        return new TaskFact(
                event.payload().evaluationTaskId(),
                event.payload().submissionId(),
                "JAVA",
                event.payload().contentVersion(),
                event.aggregateRevision(),
                status,
                receivable
        );
    }

    private static Message message(String body) {
        MessageProperties properties = new MessageProperties();
        properties.setDeliveryTag(42L);
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }
}

package lwj.code.server.outbox.application.service;

import lwj.code.server.api.UuidGenerator;
import lwj.code.server.outbox.application.OutboxEventRepository;
import lwj.code.server.outbox.application.OutboxMessagePublisher;
import lwj.code.server.outbox.domain.OutboxAggregateType;
import lwj.code.server.outbox.domain.OutboxEvent;
import lwj.code.server.outbox.domain.OutboxEventStatus;
import lwj.code.server.outbox.domain.OutboxEventType;
import lwj.code.server.outbox.domain.PublishResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 10, 0);
    private static final Clock CLOCK = Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    private static final String CLAIM_TOKEN = "claim-token-1";
    private static final UUID CLAIM_TOKEN_UUID = UUID.fromString("00000000-0000-7000-8000-000000000001");

    @Mock
    private OutboxEventRepository outboxRepository;

    @Mock
    private UuidGenerator uuidGenerator;

    @Mock
    private OutboxMessagePublisher publisher;

    private OutboxRelay relay;

    @BeforeEach
    void setUp() {
        relay = new OutboxRelay(outboxRepository, uuidGenerator, publisher, CLOCK);
        ReflectionTestUtils.setField(relay, "batchSize", 1);
        ReflectionTestUtils.setField(relay, "claimLease", Duration.ofSeconds(30));
        ReflectionTestUtils.setField(relay, "maxAttempts", 3);
        ReflectionTestUtils.setField(relay, "backoffInitial", Duration.ofSeconds(1));
        ReflectionTestUtils.setField(relay, "backoffMax", Duration.ofMinutes(1));
        ReflectionTestUtils.setField(relay, "jitterRatio", 0d);

        when(uuidGenerator.nextUuid7()).thenReturn(CLAIM_TOKEN_UUID);
    }

    @Test
    void successfulPublishMarksEventPublished() {
        OutboxEvent event = event(1);
        when(outboxRepository.claimBatch(
                NOW,
                CLAIM_TOKEN_UUID.toString(),
                NOW.plusSeconds(30),
                1
        )).thenReturn(List.of(event));
        when(publisher.publish(event))
                .thenReturn(PublishResult.success(event.eventId(), "events/evaluation.requested"));
        when(outboxRepository.markPublished(event.eventId(), CLAIM_TOKEN, NOW))
                .thenReturn(true);

        relay.pollAndPublish();

        verify(outboxRepository).markPublished(event.eventId(), CLAIM_TOKEN, NOW);
        verify(outboxRepository, never()).markRetry(any(), any(), any(), any());
        verify(outboxRepository, never()).markDead(any(), any(), any());
    }

    @Test
    void failedPublishSchedulesRetryWithBackoff() {
        OutboxEvent event = event(1);
        PublishResult failure = PublishResult.failure(
                event.eventId(),
                "events/evaluation.requested",
                new PublishResult.PublishFailure(
                        "PUBLISH_CONFIRM_TIMEOUT",
                        "confirm timeout",
                        new RuntimeException("timeout")
                )
        );
        when(outboxRepository.claimBatch(
                NOW,
                CLAIM_TOKEN_UUID.toString(),
                NOW.plusSeconds(30),
                1
        )).thenReturn(List.of(event));
        when(publisher.publish(event)).thenReturn(failure);
        when(outboxRepository.markRetry(
                event.eventId(),
                CLAIM_TOKEN,
                NOW.plusSeconds(1),
                "PUBLISH_CONFIRM_TIMEOUT"
        )).thenReturn(true);

        relay.pollAndPublish();

        verify(outboxRepository).markRetry(
                event.eventId(),
                CLAIM_TOKEN,
                NOW.plusSeconds(1),
                "PUBLISH_CONFIRM_TIMEOUT"
        );
        verify(outboxRepository, never()).markPublished(any(), any(), any());
        verify(outboxRepository, never()).markDead(any(), any(), any());
    }

    @Test
    void failedPublishAtMaximumAttemptsMarksEventDead() {
        OutboxEvent event = event(3);
        PublishResult failure = PublishResult.failure(
                event.eventId(),
                "events/evaluation.requested",
                new PublishResult.PublishFailure(
                        "PUBLISH_NACK",
                        "broker rejected message",
                        null
                )
        );
        when(outboxRepository.claimBatch(
                NOW,
                CLAIM_TOKEN_UUID.toString(),
                NOW.plusSeconds(30),
                1
        )).thenReturn(List.of(event));
        when(publisher.publish(event)).thenReturn(failure);
        when(outboxRepository.markDead(event.eventId(), CLAIM_TOKEN, "PUBLISH_NACK"))
                .thenReturn(true);

        relay.pollAndPublish();

        verify(outboxRepository).markDead(
                event.eventId(),
                CLAIM_TOKEN,
                "PUBLISH_NACK"
        );
        verify(outboxRepository, never()).markPublished(any(), any(), any());
        verify(outboxRepository, never()).markRetry(any(), any(), any(), any());
    }

    @Test
    void invalidEventIsMarkedDeadWithoutPublishing() {
        OutboxEvent event = event(1, "");
        when(outboxRepository.claimBatch(
                NOW,
                CLAIM_TOKEN_UUID.toString(),
                NOW.plusSeconds(30),
                1
        )).thenReturn(List.of(event));
        when(outboxRepository.markDead(event.eventId(), CLAIM_TOKEN, "INVALID_OUTBOX_EVENT"))
                .thenReturn(true);

        relay.pollAndPublish();

        verify(outboxRepository).markDead(event.eventId(), CLAIM_TOKEN, "INVALID_OUTBOX_EVENT");
        verifyNoPublish(event);
        verify(outboxRepository, never()).markRetry(any(), any(), any(), any());
    }

    @Test
    void invalidEventDoesNotPreventLaterEventsFromBeingPublished() {
        ReflectionTestUtils.setField(relay, "batchSize", 2);
        OutboxEvent invalidEvent = event(1, "");
        OutboxEvent validEvent = event(1);
        when(outboxRepository.claimBatch(
                NOW,
                CLAIM_TOKEN_UUID.toString(),
                NOW.plusSeconds(30),
                2
        )).thenReturn(List.of(invalidEvent, validEvent));
        when(outboxRepository.markDead(invalidEvent.eventId(), CLAIM_TOKEN, "INVALID_OUTBOX_EVENT"))
                .thenReturn(true);
        when(publisher.publish(validEvent))
                .thenReturn(PublishResult.success(validEvent.eventId(), "events/evaluation.requested"));
        when(outboxRepository.markPublished(validEvent.eventId(), CLAIM_TOKEN, NOW))
                .thenReturn(true);

        relay.pollAndPublish();

        verify(outboxRepository).markDead(invalidEvent.eventId(), CLAIM_TOKEN, "INVALID_OUTBOX_EVENT");
        verify(publisher).publish(validEvent);
        verify(outboxRepository).markPublished(validEvent.eventId(), CLAIM_TOKEN, NOW);
    }

    private void verifyNoPublish(OutboxEvent event) {
        verify(publisher, never()).publish(event);
    }

    private OutboxEvent event(int attempts) {
        return event(attempts, "018f0000-0000-7000-8000-000000000101");
    }

    private OutboxEvent event(int attempts, String eventId) {
        return OutboxEvent.builder()
                .eventId(eventId)
                .eventType(OutboxEventType.EVALUATION_REQUESTED)
                .schemaVersion(1)
                .aggregateType(OutboxAggregateType.EVALUATION_TASK)
                .aggregateId("018f0000-0000-7000-8000-000000000102")
                .aggregateRevision(0)
                .traceId("trace-relay-test")
                .payloadJson("{\"submission_id\":\"submission-1\"}")
                .occurredAt(NOW)
                .status(OutboxEventStatus.PUBLISHING)
                .attempts(attempts)
                .nextAttemptAt(NOW)
                .claimToken(CLAIM_TOKEN)
                .claimedUntil(NOW.plusSeconds(30))
                .createdAt(NOW)
                .publishedAt(null)
                .build();
    }
}

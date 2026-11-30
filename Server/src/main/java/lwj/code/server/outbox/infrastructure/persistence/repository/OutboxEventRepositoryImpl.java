package lwj.code.server.outbox.infrastructure.persistence.repository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lwj.code.server.outbox.application.OutboxEventRepository;
import lwj.code.server.outbox.domain.OutboxEvent;
import lwj.code.server.outbox.domain.OutboxEventStatus;
import lwj.code.server.outbox.application.exception.OutboxPersistenceException;
import lwj.code.server.outbox.infrastructure.persistence.entity.OutboxEventEntity;
import lwj.code.server.outbox.infrastructure.persistence.mapper.OutboxEventMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
@Slf4j
@RequiredArgsConstructor
public class OutboxEventRepositoryImpl implements OutboxEventRepository {

    private final OutboxEventMapper outboxEventMapper;

    /** 新增 Outbox 事件记录；调用方负责将其纳入业务创建事务。 */
    @Override
    public OutboxEvent save(OutboxEvent event) {
        validateEvent(event);

        OutboxEventEntity entity = toEntity(event);
        int rows = outboxEventMapper.insert(entity);
        if (rows != 1) {
            throw new OutboxPersistenceException(
                    "Outbox 事件写入失败，eventId=" + event.eventId() + ", affectedRows=" + rows
            );
        }
        return event;
    }


    @Override
    public List<OutboxEvent> claimBatch(LocalDateTime now, String claimToken, LocalDateTime claimedUntil, int limit) {
        if (now == null || claimedUntil == null) {
            throw new IllegalArgumentException("领取时间不能为空");
        }
        requireText(claimToken, "claimToken");
        if (limit < 1) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        List<OutboxEventEntity> entities = outboxEventMapper.selectClaimable(now, limit);
        return entities.stream()
                .filter(entity -> {
                    if (outboxEventMapper.claim(entity.getEventId(), now, claimToken, claimedUntil) != 1) {
                        return false;
                    }
                    entity.setStatus(OutboxEventStatus.PUBLISHING.name());
                    entity.setAttempts(entity.getAttempts() + 1);
                    entity.setClaimToken(claimToken);
                    entity.setClaimedUntil(claimedUntil);
                    return true;
                })
                .map(this::fromEntity)
                .toList();
    }

    @Override
    public boolean markPublished(String eventId, String claimToken, LocalDateTime publishedAt) {
        requireText(eventId, "eventId");
        requireText(claimToken, "claimToken");
        if (publishedAt == null) {
            throw new IllegalArgumentException("publishedAt 不能为空");
        }
        return outboxEventMapper.markPublished(eventId, claimToken, publishedAt) == 1;
    }

    @Override
    public boolean markRetry(String eventId, String claimToken, LocalDateTime nextAttemptAt, String errorCode) {
        requireText(eventId, "eventId");
        requireText(claimToken, "claimToken");
        requireText(errorCode, "errorCode");
        if (nextAttemptAt == null) {
            throw new IllegalArgumentException("nextAttemptAt 不能为空");
        }
        return outboxEventMapper.markRetry(eventId, claimToken, nextAttemptAt, errorCode) == 1;
    }

    @Override
    public boolean markDead(String eventId, String claimToken, String errorCode) {
        requireText(eventId, "eventId");
        requireText(claimToken, "claimToken");
        requireText(errorCode, "errorCode");
        return outboxEventMapper.markDead(eventId, claimToken, errorCode) == 1;
    }

    private void validateEvent(OutboxEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("Outbox 事件不能为空");
        }
        requireText(event.eventId(), "eventId");
        if (event.eventType() == null) {
            throw new IllegalArgumentException("eventType 不能为空");
        }
        if (event.aggregateType() == null) {
            throw new IllegalArgumentException("aggregateType 不能为空");
        }
        requireText(event.aggregateId(), "aggregateId");
        requireText(event.traceId(), "traceId");
        requireText(event.payloadJson(), "payloadJson");
        if (event.schemaVersion() < 1) {
            throw new IllegalArgumentException("schemaVersion 必须大于或等于 1");
        }
        if (event.aggregateRevision() < 0) {
            throw new IllegalArgumentException("aggregateRevision 不能小于 0");
        }
        if (event.status() == null) {
            throw new IllegalArgumentException("Outbox 事件状态不能为空");
        }
        if (event.attempts() < 0) {
            throw new IllegalArgumentException("attempts 不能小于 0");
        }
        if (event.occurredAt() == null || event.nextAttemptAt() == null || event.createdAt() == null) {
            throw new IllegalArgumentException("Outbox 事件发生时间、下次投递时间和创建时间不能为空");
        }
    }

    private void requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
    }

    private OutboxEventEntity toEntity(OutboxEvent event) {
        return OutboxEventEntity.builder()
                .eventId(event.eventId())
                .eventType(event.eventType().value())
                .schemaVersion(event.schemaVersion())
                .aggregateType(event.aggregateType().name())
                .aggregateId(event.aggregateId())
                .aggregateRevision(event.aggregateRevision())
                .traceId(event.traceId())
                .payloadJson(event.payloadJson())
                .occurredAt(event.occurredAt())
                .status(event.status().name())
                .attempts(event.attempts())
                .nextAttemptAt(event.nextAttemptAt())
                .claimToken(event.claimToken())
                .claimedUntil(event.claimedUntil())
                .lastErrorCode(event.lastErrorCode())
                .createdAt(event.createdAt())
                .publishedAt(event.publishedAt())
                .build();
    }

    private OutboxEvent fromEntity(OutboxEventEntity entity) {
        return OutboxEvent.builder()
                .eventId(entity.getEventId())
                .eventType(lwj.code.server.outbox.domain.OutboxEventType.fromValue(entity.getEventType()))
                .schemaVersion(entity.getSchemaVersion())
                .aggregateType(lwj.code.server.outbox.domain.OutboxAggregateType.valueOf(entity.getAggregateType()))
                .aggregateId(entity.getAggregateId())
                .aggregateRevision(entity.getAggregateRevision())
                .traceId(entity.getTraceId())
                .payloadJson(entity.getPayloadJson())
                .occurredAt(entity.getOccurredAt())
                .status(lwj.code.server.outbox.domain.OutboxEventStatus.valueOf(entity.getStatus()))
                .attempts(entity.getAttempts())
                .nextAttemptAt(entity.getNextAttemptAt())
                .claimToken(entity.getClaimToken())
                .claimedUntil(entity.getClaimedUntil())
                .lastErrorCode(entity.getLastErrorCode())
                .createdAt(entity.getCreatedAt())
                .publishedAt(entity.getPublishedAt())
                .build();
    }
}

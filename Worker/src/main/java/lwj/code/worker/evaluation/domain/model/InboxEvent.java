package lwj.code.worker.evaluation.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Worker 已持久接收某个事件的领域事实。 */
public record InboxEvent(
        String consumerName,
        UUID eventId,
        String eventType,
        int schemaVersion,
        UUID aggregateId,
        long aggregateRevision,
        String traceId,
        Instant occurredAt,
        String payloadSha256,
        Instant receivedAt
) {
    public InboxEvent {
        if (consumerName == null || consumerName.isBlank()) {
            throw new IllegalArgumentException("consumerName 不能为空");
        }
        Objects.requireNonNull(eventId, "eventId 不能为空");
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("eventType 不能为空");
        }
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion 必须大于等于 1");
        }
        Objects.requireNonNull(aggregateId, "aggregateId 不能为空");
        if (aggregateRevision < 0) {
            throw new IllegalArgumentException("aggregateRevision 不能为负数");
        }
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId 不能为空");
        }
        Objects.requireNonNull(occurredAt, "occurredAt 不能为空");
        if (payloadSha256 == null || !payloadSha256.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("payloadSha256 必须是 64 位小写十六进制摘要");
        }
        Objects.requireNonNull(receivedAt, "receivedAt 不能为空");
    }
}

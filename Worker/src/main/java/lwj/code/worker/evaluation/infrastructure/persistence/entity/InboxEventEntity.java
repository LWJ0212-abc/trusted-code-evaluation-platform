package lwj.code.worker.evaluation.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lwj.code.worker.evaluation.domain.model.InboxEvent;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Worker Inbox 去重记录。
 *
 * <p>表主键由 {@code consumer_name + event_id} 组成；持久化访问使用显式 SQL，
 * 不通过 MyBatis-Plus 的单主键 CRUD 方法操作。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName("worker_inbox_event")
public class InboxEventEntity {

    /** 消费者名称，与事件 ID 一起构成 Inbox 去重键。 */
    @TableField("consumer_name")
    private String consumerName;

    /** 消息的稳定事件 ID。 */
    @TableField("event_id")
    private String eventId;

    /** 收到的事件类型。 */
    @TableField("event_type")
    private String eventType;

    /** 收到的事件契约版本。 */
    @TableField("schema_version")
    private Integer schemaVersion;

    /** 事件信封中的聚合 ID。 */
    @TableField("aggregate_id")
    private String aggregateId;

    /** 事件描述的聚合版本。 */
    @TableField("aggregate_revision")
    private Long aggregateRevision;

    /** 用于跨服务追踪本次消息处理的标识。 */
    @TableField("trace_id")
    private String traceId;

    /** 事件生产方声明的发生时间。 */
    @TableField("occurred_at")
    private LocalDateTime occurredAt;

    /** 载荷摘要，用于识别同一事件 ID 对应的内容冲突。 */
    @TableField("payload_sha256")
    private String payloadSha256;

    /** Worker 首次持久接收该事件的时间。 */
    @TableField("received_at")
    private LocalDateTime receivedAt;

    public static InboxEventEntity fromDomain(InboxEvent event) {
        return InboxEventEntity.builder()
                .consumerName(event.consumerName())
                .eventId(event.eventId().toString())
                .eventType(event.eventType())
                .schemaVersion(event.schemaVersion())
                .aggregateId(event.aggregateId().toString())
                .aggregateRevision(event.aggregateRevision())
                .traceId(event.traceId())
                .occurredAt(LocalDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC))
                .payloadSha256(event.payloadSha256())
                .receivedAt(LocalDateTime.ofInstant(event.receivedAt(), ZoneOffset.UTC))
                .build();
    }

    public InboxEvent toDomain() {
        return new InboxEvent(
                consumerName,
                UUID.fromString(eventId),
                eventType,
                schemaVersion,
                UUID.fromString(aggregateId),
                aggregateRevision,
                traceId,
                occurredAt.toInstant(ZoneOffset.UTC),
                payloadSha256,
                receivedAt.toInstant(ZoneOffset.UTC)
        );
    }
}

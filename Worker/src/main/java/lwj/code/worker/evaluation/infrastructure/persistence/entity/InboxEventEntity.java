package lwj.code.worker.evaluation.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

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

    @TableField("consumer_name")
    private String consumerName;

    @TableField("event_id")
    private String eventId;

    @TableField("event_type")
    private String eventType;

    @TableField("schema_version")
    private Integer schemaVersion;

    @TableField("aggregate_id")
    private String aggregateId;

    @TableField("aggregate_revision")
    private Long aggregateRevision;

    @TableField("trace_id")
    private String traceId;

    @TableField("occurred_at")
    private LocalDateTime occurredAt;

    @TableField("payload_sha256")
    private String payloadSha256;

    @TableField("received_at")
    private LocalDateTime receivedAt;
}

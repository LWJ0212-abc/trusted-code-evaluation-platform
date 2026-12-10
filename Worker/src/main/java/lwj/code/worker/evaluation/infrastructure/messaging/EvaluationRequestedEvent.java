package lwj.code.worker.evaluation.infrastructure.messaging;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * {@code evaluation.requested} v1 事件信封，字段命名按契约序列化为 snake_case。
 *
 * <p>该 DTO 只承载消息数据；事件格式和引用关系需由消费流程另行校验。</p>
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationRequestedEvent(
        /** 稳定事件标识，重投递时保持不变并用于 Inbox 去重。 */
        String eventId,
        /** 事件类型，当前消费者只接受 evaluation.requested。 */
        String eventType,
        /** 事件契约版本。 */
        int schemaVersion,
        /** 事件发生时间，契约要求使用 UTC RFC 3339 时间。 */
        String occurredAt,
        /** 被事件描述的聚合标识，此事件中应等于评测任务 ID。 */
        String aggregateId,
        /** 聚合版本号以字符串传输，避免 bigint 精度损失。 */
        String aggregateRevision,
        /** 链路追踪标识，不用于身份认证或授权。 */
        String traceId,
        /** 评测请求的业务载荷。 */
        EvaluationRequestedPayload payload
) {
    /** 当前支持的事件类型。 */
    public static final String EVENT_TYPE = "evaluation.requested";
    /** 当前支持的事件契约版本。 */
    public static final int SCHEMA_VERSION = 1;
}

package lwj.code.server.outbox.infrastructure.messaging;

import lombok.RequiredArgsConstructor;
import lwj.code.server.evaluation.infrastructure.EvaluationRequestedEvent;
import lwj.code.server.evaluation.infrastructure.EvaluationRequestedPayload;
import lwj.code.server.outbox.application.OutboxMessagePublisher;
import lwj.code.server.outbox.domain.OutboxEvent;
import lwj.code.server.outbox.domain.OutboxEventStatus;
import lwj.code.server.outbox.domain.OutboxEventType;
import lwj.code.server.outbox.domain.PublishResult;
import org.jspecify.annotations.NonNull;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 基于 RabbitMQ 的 Outbox 发件箱消息发布器。
 * 负责将待发送的 Outbox 事件转换为 MQ 消息、投递到 Broker，并同步等待 Confirm / Return 结果。
 */
@Component
@RequiredArgsConstructor
public class RabbitMqOutboxMessagePublisher implements OutboxMessagePublisher {

    // Spring AMQP 消息发送模板，封装了连接、通道、序列化与发送确认能力
    private final RabbitTemplate rabbitTemplate;
    // Jackson 对象映射器，用于 JSON 反序列化与序列化
    private final ObjectMapper objectMapper;

    @Value("${tcep.outbox.relay.publisher-confirm-timeout}")
    private  Duration publisherConfirmTimeout;
    /**
     * 发布单条 Outbox 事件到 RabbitMQ。
     *
     * @param event 发件箱事件领域对象
     * @return 发布结果（成功或失败及失败原因码/异常）
     */
    @Override
    public PublishResult publish(OutboxEvent event) {
        // 1. 参数与状态前置校验：仅允许发布处于 PENDING（待发送）状态的事件
        if (event == null) {
            throw new IllegalArgumentException("Event 不能为空");
        }

        if (event.status() != OutboxEventStatus.PENDING
                && event.status() != OutboxEventStatus.PUBLISHING) {
            throw new IllegalArgumentException("当前事件状态不能发布");
        }


        // 用于记录当前事件对应的 "交换机/路由键" 描述，失败时作为上下文返回
        String routeInfoMsg = null;

        // 2. 根据事件类型分发到对应的组装与发送逻辑
        try {
            routeInfoMsg = routeInfo(event.eventType());
            return switch (event.eventType()) {
                // 评估请求事件：解析载荷、组装标准事件契约并发送到 RabbitMQ
                case EVALUATION_REQUESTED -> publishEvaluationRequested(event);
            };
        } catch (TimeoutException e) {
            // 在指定超时时间内未收到 Broker 的 Confirm 回执（可能是网络抖动或 Broker 卡顿）
            return PublishResult.failure(
                    event.eventId(),
                    routeInfoMsg,
                    new PublishResult.PublishFailure(
                            "PUBLISH_CONFIRM_TIMEOUT",
                            "等待 RabbitMQ confirm 超时",
                            e
                    )
            );
        } catch (InterruptedException e) {
            // 当前等待线程被中断：恢复线程中断状态，避免吞掉中断信号
            Thread.currentThread().interrupt();
            return PublishResult.failure(
                    event.eventId(),
                    routeInfoMsg,
                    new PublishResult.PublishFailure(
                            "PUBLISH_INTERRUPTED",
                            "等待 RabbitMQ confirm 时线程被中断",
                            e
                    )
            );
        } catch (ExecutionException e) {
            // Future 异步执行过程中抛出异常
            return PublishResult.failure(
                    event.eventId(),
                    routeInfoMsg,
                    new PublishResult.PublishFailure(
                            "PUBLISH_CONFIRM_FAILED",
                            e.getMessage(),
                            e
                    )
            );
        } catch (Exception e) {
            // 兜底处理其他异常（如 JSON 解析/序列化失败、MQ 连接异常等）
            return PublishResult.failure(
                    event.eventId(),
                    routeInfoMsg,
                    new PublishResult.PublishFailure(
                            "PUBLISH_FAILED",
                            e.getMessage(),
                            e
                    )
            );
        }
    }

    /**
     * 处理并发送 EVALUATION_REQUESTED（评估请求）类型的 Outbox 事件。
     */
    private PublishResult publishEvaluationRequested(OutboxEvent event) throws Exception {
        // 1. 将 Outbox 表中存储的 JSON 字符串反序列化为业务载荷对象
        EvaluationRequestedPayload payloadJson = objectMapper.readValue(
                event.payloadJson(),
                EvaluationRequestedPayload.class
        );

        // 2. 结合 Outbox 元数据与业务载荷，组装对外发布的标准化事件对象
        EvaluationRequestedEvent evaluationRequestedEvent = getEvaluationRequestedEvent(event, payloadJson);

        // 3. 将完整的事件对象序列化为 JSON 字符串作为消息体
        String payload = objectMapper.writeValueAsString(evaluationRequestedEvent);

        // 获取目标交换机与路由键（注意：当前引用了 RabbitTopologyConfiguration 中的常量，需确保其访问权限可见）
        String exchange = RabbitTopologyConfiguration.EVENTS_EXCHANGE;
        String routingKey = RabbitTopologyConfiguration.REQUESTED_ROUTING_KEY;

        // 创建 CorrelationData，使用 event.eventId() 作为关联 ID，用于追踪该条消息的 Confirm/Return 回执
        CorrelationData correlationData = new CorrelationData(event.eventId());

        // 发送消息到指定交换机与路由键，并通过 MessagePostProcessor 在发送前补充消息头属性
        rabbitTemplate.convertAndSend(
                exchange,
                routingKey,
                payload,
                message -> {
                    // 声明消息体格式为 JSON，方便消费者或运维工具识别
                    message.getMessageProperties().setContentType("application/json");
                    // 设置协议层 messageId，便于下游消费者做幂等去重
                    message.getMessageProperties().setMessageId(event.eventId());
                    // 设置协议层 correlationId，用于全链路日志追踪
                    message.getMessageProperties().setCorrelationId(event.traceId());
                    return message;
                },
                correlationData
        );

        // 4. 阻塞等待 Broker 异步返回的 Confirm 结果，最多等待 5 秒
        CorrelationData.Confirm confirm = correlationData.getFuture().get(publisherConfirmTimeout.toMillis(),TimeUnit.MILLISECONDS);

        // 5. 根据 Return 和 Confirm 结果判定投递是否成功
        // 若开启了 mandatory 且消息到达 Exchange 但未能路由到任何 Queue，会触发 ReturnedMessage
        if (correlationData.getReturned() != null) {
            return PublishResult.failure(
                    event.eventId(),
                    exchange + "/" + routingKey,
                    new PublishResult.PublishFailure(
                            "MESSAGE_RETURNED",
                            Objects.requireNonNull(correlationData.getReturned()).getReplyText(),
                            null
                    )
            );
        }

        // 若 Broker 返回 Nack（ack == false），说明 Broker 未成功接收/确认该消息
        if (!confirm.ack()) {
            return PublishResult.failure(
                    event.eventId(),
                    exchange + "/" + routingKey,
                    new PublishResult.PublishFailure(
                            "PUBLISH_NACK",
                            confirm.reason(),
                            null
                    )
            );
        }

        // 消息已投递且 Broker 确认接收，返回成功结果
        return PublishResult.success(event.eventId(), routeInfo(event.eventType()));
    }

    /**
     * 组装对外发布的 EvaluationRequestedEvent 事件结构。
     */
    private static @NonNull EvaluationRequestedEvent getEvaluationRequestedEvent(
            OutboxEvent event,
            EvaluationRequestedPayload payloadJson
    ) {
        // 将事件发生时间按 UTC 偏移量转为 Instant，再格式化为 ISO-8601 UTC 字符串（例如 2026-11-30T10:36:00Z）
        // 注意：若 event.occurredAt() 为 LocalDateTime，atOffset(ZoneOffset.UTC) 会按 UTC 解释而不做时区偏移换算
        String now = event.occurredAt().atOffset(ZoneOffset.UTC).toInstant().toString();

        return new EvaluationRequestedEvent(
                event.eventId(),                        // 事件唯一 ID
                event.eventType().value(),              // 事件类型编码/值
                event.schemaVersion(),                  // 事件协议版本号（用于演进兼容）
                now,                                    // 事件发生时间（ISO-8601 UTC 字符串）
                event.aggregateId(),                    // 聚合根 ID（业务实体标识）
                String.valueOf(event.aggregateRevision()), // 聚合根版本号（转为字符串传输）
                event.traceId(),                        // 链路追踪 ID
                payloadJson                             // 具体的评估请求业务载荷
        );
    }

    /**
     * 根据事件类型生成可读的路由信息字符串（交换机/路由键），用于日志与失败结果记录。
     */
    private String routeInfo(OutboxEventType eventType) {
        return switch (eventType) {
            case EVALUATION_REQUESTED ->
                    RabbitTopologyConfiguration.EVENTS_EXCHANGE
                            + "/"
                            + RabbitTopologyConfiguration.REQUESTED_ROUTING_KEY;
        };
    }
}
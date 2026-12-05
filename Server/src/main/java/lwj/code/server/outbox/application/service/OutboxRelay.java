package lwj.code.server.outbox.application.service;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lwj.code.server.api.UuidGenerator;
import lwj.code.server.outbox.application.OutboxEventRepository;
import lwj.code.server.outbox.application.OutboxMessagePublisher;
import lwj.code.server.outbox.application.exception.InvalidOutboxEventException;
import lwj.code.server.outbox.domain.OutboxEvent;
import lwj.code.server.outbox.domain.OutboxEventStatus;
import lwj.code.server.outbox.domain.PublishResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxRelay {
    private final OutboxEventRepository outboxRepository;
    private final UuidGenerator uuidGenerator;
    private final OutboxMessagePublisher publisher;
    private final Clock clock;


    @Value("${tcep.outbox.relay.batch-size}")
    private int batchSize;

    @Value("${tcep.outbox.relay.claim-lease}")
    private Duration claimLease;

    @Value("${tcep.outbox.relay.max-publish-attempts}")
    private int maxAttempts;

    @Value("${tcep.outbox.relay.backoff.initial}")
    private Duration backoffInitial;

    @Value("${tcep.outbox.relay.backoff.max}")
    private Duration backoffMax;

    @Value("${tcep.outbox.relay.backoff.jitter-ratio}")
    private double jitterRatio;

    /**
     * 定时轮询与并发控制入口
     * 触发频率受配置中的 poll-interval 控制（通常配合 @Scheduled 使用）
     */
    @Scheduled(fixedDelayString = "${tcep.outbox.relay.poll-interval}")
    public void pollAndPublish(){
        //* 获取当前时间
        LocalDateTime now=LocalDateTime.now(clock);
        String claimToken= String.valueOf(uuidGenerator.nextUuid7());
        //* 查询待待发布的任务
        List<OutboxEvent> events=outboxRepository.claimBatch(
                now,
                claimToken,
                now.plus(claimLease),
                batchSize
        );
        if (events==null) return;
        for (OutboxEvent event : events) {
            try {
                publishOne(event);
            } catch (InvalidOutboxEventException exception) {
                log.error("Outbox 事件非法，eventId={}", event.eventId(), exception);
                markDead(event, "INVALID_OUTBOX_EVENT");
            } catch (RuntimeException exception) {
                log.error("处理 Outbox 事件失败，eventId={}", event.eventId(), exception);
                markRetry(event, "PUBLISH_EXCEPTION");
            }
        }
    }

    private void markRetry(OutboxEvent event, String errorCode) {
        LocalDateTime now = LocalDateTime.now(clock);

        if (event.attempts() < maxAttempts) {
            LocalDateTime nextAttemptAt =
                    calculateNextAttemptAt(event, now);

            boolean updated = outboxRepository.markRetry(
                    event.eventId(),
                    event.claimToken(),
                    nextAttemptAt,
                    errorCode
            );

            if (!updated) {
                log.warn("标记 Outbox 重试失败，eventId={}", event.eventId());
            }
            return;
        }

        markDead(event, errorCode);
    }

    private void markDead(OutboxEvent event, String errorCode) {
        boolean updated = outboxRepository.markDead(
                event.eventId(),
                event.claimToken(),
                errorCode
        );

        if (!updated) {
            log.warn("标记 Outbox 为 DEAD 失败，eventId={}", event.eventId());
        }
    }

    /**
     * 单条消息投递与状态扭转核心
     *
     * @param event 当前需要投递的本地事件
     */
    private void publishOne(OutboxEvent event) {
        // 非法事件会抛 InvalidOutboxEventException，
        // 由外层循环捕获并 markDead
        validEvent(event);

        // publisher.publish 抛出的 RuntimeException
        // 由外层循环捕获并 markRetry
        PublishResult result = publisher.publish(event);

        if (!result.success()) {
            markRetry(event, result.failure().code());
            return;
        }

        LocalDateTime now = LocalDateTime.now(clock);
        boolean updated = outboxRepository.markPublished(
                event.eventId(),
                event.claimToken(),
                now
        );

        if (!updated) {
            log.warn("标记 Outbox 为 PUBLISHED 失败，eventId={}", event.eventId());
        }
    }

    private LocalDateTime calculateNextAttemptAt(OutboxEvent event, LocalDateTime now) {
        Duration delay=backoffInitial;

        if (delay.compareTo(backoffMax)>0){
            delay=backoffMax;
        }

        for (int i=1;i<event.attempts();i++){
            if (delay.compareTo(backoffMax)>=0){
                break;
            }
            Duration doubled=delay.multipliedBy(2);
            delay=doubled.compareTo(backoffMax)>0?
                    backoffMax:
                    doubled;
        }
        // 添加抖动，例如 jitter-ratio = 0.2，实际等待时间为 80% 到 120%
        double factor = jitterRatio == 0
                ? 1.0
                : 1.0 + ThreadLocalRandom.current()
                .nextDouble(-jitterRatio, jitterRatio);
        long delayMillis= Math.round(delay.toMillis()*factor);

        delayMillis= Math.clamp(delayMillis, 0, backoffMax.toMillis());
        return now.plus(delayMillis, TimeUnit.MILLISECONDS.toChronoUnit());
    }

    private void validEvent(OutboxEvent event) {
        if (event == null) {
            throw new InvalidOutboxEventException("Outbox 事件不能为空");
        }

        if (event.eventId() == null || event.eventId().isBlank()) {
            throw new InvalidOutboxEventException("eventId 不能为空");
        }

        if (event.eventType() == null) {
            throw new InvalidOutboxEventException("eventType 不能为空");
        }

        if (event.aggregateType() == null) {
            throw new InvalidOutboxEventException("aggregateType 不能为空");
        }

        if (event.aggregateId() == null || event.aggregateId().isBlank()) {
            throw new InvalidOutboxEventException("aggregateId 不能为空");
        }

        if (event.traceId() == null || event.traceId().isBlank()) {
            throw new InvalidOutboxEventException("traceId 不能为空");
        }

        if (event.payloadJson() == null || event.payloadJson().isBlank()) {
            throw new InvalidOutboxEventException("payloadJson 不能为空");
        }

        if (event.schemaVersion() < 1) {
            throw new InvalidOutboxEventException("schemaVersion 必须大于等于 1");
        }

        if (event.aggregateRevision() < 0) {
            throw new InvalidOutboxEventException("aggregateRevision 不能小于 0");
        }

        if (event.status() != OutboxEventStatus.PUBLISHING) {
            throw new InvalidOutboxEventException("Relay 只能发布 PUBLISHING 状态的事件");
        }

        if (event.attempts() < 1) {
            throw new InvalidOutboxEventException("已领取事件的 attempts 必须大于 0");
        }

        if (event.claimToken() == null || event.claimToken().isBlank()) {
            throw new InvalidOutboxEventException("claimToken 不能为空");
        }

        if (event.claimedUntil() == null) {
            throw new InvalidOutboxEventException("claimedUntil 不能为空");
        }

        if (event.occurredAt() == null
                || event.nextAttemptAt() == null
                || event.createdAt() == null) {
            throw new InvalidOutboxEventException("事件时间字段不能为空");
        }

        if (event.publishedAt() != null) {
            throw new InvalidOutboxEventException("未发布事件的 publishedAt 必须为空");
        }
    }
}

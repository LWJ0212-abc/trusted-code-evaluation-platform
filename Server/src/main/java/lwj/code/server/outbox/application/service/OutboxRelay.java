package lwj.code.server.outbox.application.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lwj.code.server.api.UuidGenerator;
import lwj.code.server.outbox.application.OutboxEventRepository;
import lwj.code.server.outbox.application.OutboxMessagePublisher;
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
        for (OutboxEvent event:events){
            publishOne(event);
        }
    }

    /**
     * 单条消息投递与状态扭转核心
     *
     * @param event 当前需要投递的本地事件
     */
    private void publishOne(OutboxEvent event) {

        //*1. 校验事件。
        validEvent(event);
        //*2. 调用 publisher.publish(event)。
        PublishResult result = publisher.publish(event);
        LocalDateTime now=LocalDateTime.now(clock);
        //*3. 成功则 markPublished(...)。
        if (result.success()){
            boolean updated = outboxRepository.markPublished(
                    event.eventId(),
                    event.claimToken(),
                    now
            );

            if (!updated) {
                log.warn("标记 Outbox 为 PUBLISHED 失败，eventId={}", event.eventId());
            }
            return;
            //*4. 失败则判断重试次数。
        }else{
            //*5. 未超过上限则 markRetry(...)。
            if (event.attempts()<maxAttempts){
                LocalDateTime nextAttemptAt = calculateNextAttemptAt(event, now);
                boolean updated=outboxRepository.markRetry(
                        event.eventId(),
                        event.claimToken(),
                    nextAttemptAt,
                        result.failure().code()
                );
                if (!updated) {
                    log.warn("标记 Outbox 重试失败，eventId={}", event.eventId());
                }
            }else{
                boolean updated = outboxRepository.markDead(
                        event.eventId(),
                        event.claimToken(),
                        result.failure().code()
                );

                if (!updated) {
                    log.warn("标记 Outbox 为 DEAD 失败，eventId={}", event.eventId());
                }
                return;
            }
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
            throw new IllegalArgumentException("Outbox 事件不能为空");
        }

        if (event.eventId() == null || event.eventId().isBlank()) {
            throw new IllegalArgumentException("eventId 不能为空");
        }

        if (event.eventType() == null) {
            throw new IllegalArgumentException("eventType 不能为空");
        }

        if (event.aggregateType() == null) {
            throw new IllegalArgumentException("aggregateType 不能为空");
        }

        if (event.aggregateId() == null || event.aggregateId().isBlank()) {
            throw new IllegalArgumentException("aggregateId 不能为空");
        }

        if (event.traceId() == null || event.traceId().isBlank()) {
            throw new IllegalArgumentException("traceId 不能为空");
        }

        if (event.payloadJson() == null || event.payloadJson().isBlank()) {
            throw new IllegalArgumentException("payloadJson 不能为空");
        }

        if (event.schemaVersion() < 1) {
            throw new IllegalArgumentException("schemaVersion 必须大于等于 1");
        }

        if (event.aggregateRevision() < 0) {
            throw new IllegalArgumentException("aggregateRevision 不能小于 0");
        }

        if (event.status() != OutboxEventStatus.PUBLISHING) {
            throw new IllegalArgumentException("Relay 只能发布 PUBLISHING 状态的事件");
        }

        if (event.attempts() < 1) {
            throw new IllegalArgumentException("已领取事件的 attempts 必须大于 0");
        }

        if (event.claimToken() == null || event.claimToken().isBlank()) {
            throw new IllegalArgumentException("claimToken 不能为空");
        }

        if (event.claimedUntil() == null) {
            throw new IllegalArgumentException("claimedUntil 不能为空");
        }

        if (event.occurredAt() == null
                || event.nextAttemptAt() == null
                || event.createdAt() == null) {
            throw new IllegalArgumentException("事件时间字段不能为空");
        }

        if (event.publishedAt() != null) {
            throw new IllegalArgumentException("未发布事件的 publishedAt 必须为空");
        }
    }
}

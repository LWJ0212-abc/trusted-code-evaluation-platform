package lwj.code.server.outbox.application;

import lwj.code.server.outbox.application.exception.OutboxPersistenceException;
import lwj.code.server.outbox.domain.OutboxEvent;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Outbox 事件仓储接口。
 * <p>
 * 定义应用层对 Outbox 事件的持久化操作，不负责向 RabbitMQ 发布消息。
 */
public interface OutboxEventRepository {

    /**
     * 新增一条 Outbox 事件记录。
     * <p>
     * 调用方应在创建业务数据的同一数据库事务中调用此方法，确保业务记录与待发布事件
     * 一起提交或回滚。
     *
     * @param event 待保存的 Outbox 事件，不能为 {@code null}
     * @return 已保存的 Outbox 事件
     * @throws IllegalArgumentException 当事件为空或必填字段不合法时抛出
     * @throws OutboxPersistenceException
     *         当数据库未能恰好插入一条记录时抛出
     * @throws org.springframework.dao.DataAccessException 当数据库访问失败时由持久层抛出
     */
    OutboxEvent save(OutboxEvent event);

    /**
     * 原子领取一批到期事件。
     *
     * 领取条件：
     * - PENDING 且 next_attempt_at <= now
     * - 或 PUBLISHING 且 claimed_until <= now
     *
     * 领取成功后：
     * - 状态改为 PUBLISHING
     * - attempts + 1
     * - 写入 claim_token
     * - 写入 claimed_until
     */
    default List<OutboxEvent> claimBatch(
            LocalDateTime now,
            String claimToken,
            LocalDateTime claimedUntil,
            int limit
    ) {
        throw new UnsupportedOperationException("批量领取 Outbox 事件未实现");
    }

    /**
     * RabbitMQ Publisher Confirm 成功后标记为已发布。
     */
    default boolean markPublished(
            String eventId,
            String claimToken,
            LocalDateTime publishedAt
    ) {
        throw new UnsupportedOperationException("标记 Outbox 事件已发布未实现");
    }

    /**
     * 发布失败，恢复为待重试状态。
     */
    default boolean markRetry(
            String eventId,
            String claimToken,
            LocalDateTime nextAttemptAt,
            String errorCode
    ) {
        throw new UnsupportedOperationException("标记 Outbox 事件重试未实现");
    }

    /**
     * 发布重试耗尽或事件不可恢复，标记为 DEAD。
     */
    default boolean markDead(
            String eventId,
            String claimToken,
            String errorCode
    ) {
        throw new UnsupportedOperationException("标记 Outbox 事件死亡未实现");
    }
}

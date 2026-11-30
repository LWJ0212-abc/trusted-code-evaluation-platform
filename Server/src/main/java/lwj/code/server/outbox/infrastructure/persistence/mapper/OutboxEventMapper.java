package lwj.code.server.outbox.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Param;
import lwj.code.server.outbox.infrastructure.persistence.entity.OutboxEventEntity;

import java.time.LocalDateTime;
import java.util.List;

public interface OutboxEventMapper extends BaseMapper<OutboxEventEntity> {

    @Select("SELECT * FROM outbox_event WHERE (status = 'PENDING' AND next_attempt_at <= #{now}) "
            + "OR (status = 'PUBLISHING' AND claimed_until <= #{now}) "
            + "ORDER BY occurred_at, event_id LIMIT #{limit}")
    List<OutboxEventEntity> selectClaimable(@Param("now") LocalDateTime now, @Param("limit") int limit);

    @Update("UPDATE outbox_event SET status = 'PUBLISHING', attempts = attempts + 1, "
            + "claim_token = #{claimToken}, claimed_until = #{claimedUntil} "
            + "WHERE event_id = #{eventId} AND ((status = 'PENDING' AND next_attempt_at <= #{now}) "
            + "OR (status = 'PUBLISHING' AND claimed_until <= #{now}))")
    int claim(@Param("eventId") String eventId, @Param("now") LocalDateTime now,
              @Param("claimToken") String claimToken, @Param("claimedUntil") LocalDateTime claimedUntil);

    @Update("UPDATE outbox_event SET status = 'PUBLISHED', published_at = #{publishedAt}, "
            + "claim_token = NULL, claimed_until = NULL, last_error_code = NULL "
            + "WHERE event_id = #{eventId} AND status = 'PUBLISHING' AND claim_token = #{claimToken}")
    int markPublished(@Param("eventId") String eventId, @Param("claimToken") String claimToken,
                      @Param("publishedAt") LocalDateTime publishedAt);

    @Update("UPDATE outbox_event SET status = 'PENDING', next_attempt_at = #{nextAttemptAt}, "
            + "claim_token = NULL, claimed_until = NULL, last_error_code = #{errorCode} "
            + "WHERE event_id = #{eventId} AND status = 'PUBLISHING' AND claim_token = #{claimToken}")
    int markRetry(@Param("eventId") String eventId, @Param("claimToken") String claimToken,
                  @Param("nextAttemptAt") LocalDateTime nextAttemptAt, @Param("errorCode") String errorCode);

    @Update("UPDATE outbox_event SET status = 'DEAD', claim_token = NULL, claimed_until = NULL, "
            + "last_error_code = #{errorCode} "
            + "WHERE event_id = #{eventId} AND status = 'PUBLISHING' AND claim_token = #{claimToken}")
    int markDead(@Param("eventId") String eventId, @Param("claimToken") String claimToken,
                 @Param("errorCode") String errorCode);
}

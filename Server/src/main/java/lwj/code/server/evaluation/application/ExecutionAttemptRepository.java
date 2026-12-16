package lwj.code.server.evaluation.application;

import lwj.code.server.evaluation.domain.ExecutionAttempt;

import java.util.Optional;
import java.util.UUID;
import java.time.Instant;
import java.util.List;

public interface ExecutionAttemptRepository {
    void save(ExecutionAttempt attempt);

    Optional<ExecutionAttempt> findById(UUID executionAttemptId);

    ExecutionAttempt findByIdForUpdate(UUID executionAttemptId);

    /** Lock an attempt when present without conflating absence with storage failures. */
    Optional<ExecutionAttempt> findOptionalByIdForUpdate(UUID executionAttemptId);

    ExecutionAttempt markExecuting(UUID executionAttemptId, UUID startRequestId,
                                   String startPayloadSha256, int attemptNo,
                                   java.time.Instant now);

    /** 保存单个连续心跳；更新受 attempt revision 条件保护。 */
    boolean markHeartbeat(UUID executionAttemptId, long expectedRevision, long heartbeatSeq,
                          UUID heartbeatRequestId, Instant heartbeatAt, Instant leaseExpiresAt);

    /** 查询到期 attempt ID 候选；业务状态与 fencing 在事务中再次核对。 */
    List<UUID> findExpiredAttemptIds(Instant now, int batchSize);

    /** 将当前活动 attempt 关账为 pre-start expiry 或 Worker failure。 */
    boolean markExpired(UUID executionAttemptId, long expectedRevision,
                        ExecutionAttempt.Status terminalStatus, Instant now);
}

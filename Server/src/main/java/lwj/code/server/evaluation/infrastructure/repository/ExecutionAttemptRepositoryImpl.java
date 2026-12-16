package lwj.code.server.evaluation.infrastructure.repository;

import lombok.RequiredArgsConstructor;
import lwj.code.server.evaluation.application.ExecutionAttemptRepository;
import lwj.code.server.evaluation.domain.ExecutionAttempt;
import lwj.code.server.evaluation.infrastructure.entity.ExecutionAttemptEntity;
import lwj.code.server.evaluation.infrastructure.mapper.ExecutionAttemptMapper;
import org.springframework.stereotype.Repository;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.Instant;
import java.util.Optional;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class ExecutionAttemptRepositoryImpl implements ExecutionAttemptRepository {

    private final ExecutionAttemptMapper executionAttemptMapper;

    @Override
    public void save(ExecutionAttempt attempt) {
        if (attempt == null) {
            throw new IllegalArgumentException("执行尝试不能为空");
        }

        int rows = executionAttemptMapper.insert(toEntity(attempt));
        if (rows != 1) {
            throw new IllegalStateException("保存执行尝试失败");
        }
    }

    @Override
    public Optional<ExecutionAttempt> findById(UUID executionAttemptId) {
        if (executionAttemptId == null) {
            throw new IllegalArgumentException("执行尝试 ID 不能为空");
        }

        ExecutionAttemptEntity entity = executionAttemptMapper.selectById(
                executionAttemptId.toString()
        );
        return entity == null
                ? Optional.empty()
                : Optional.of(toDomain(entity));
    }

    @Override
    public ExecutionAttempt findByIdForUpdate(UUID executionAttemptId) {
        if (executionAttemptId == null) throw new IllegalArgumentException("执行尝试 ID 不能为空");
        ExecutionAttemptEntity entity = executionAttemptMapper.findByIdForUpdate(executionAttemptId.toString());
        if (entity == null) throw new IllegalArgumentException("执行尝试不存在");
        return toDomain(entity);
    }

    @Override
    public Optional<ExecutionAttempt> findOptionalByIdForUpdate(UUID executionAttemptId) {
        if (executionAttemptId == null) throw new IllegalArgumentException("执行尝试 ID 不能为空");
        ExecutionAttemptEntity entity = executionAttemptMapper.findByIdForUpdate(executionAttemptId.toString());
        return entity == null ? Optional.empty() : Optional.of(toDomain(entity));
    }

    @Override
    public ExecutionAttempt markExecuting(UUID executionAttemptId, UUID startRequestId,
                                          String startPayloadSha256, int attemptNo, Instant now) {
        int rows = executionAttemptMapper.update(null,
                Wrappers.<ExecutionAttemptEntity>lambdaUpdate()
                        .eq(ExecutionAttemptEntity::getExecutionAttemptId, executionAttemptId.toString())
                        .eq(ExecutionAttemptEntity::getStatus, ExecutionAttempt.Status.LEASED.name())
                        .isNull(ExecutionAttemptEntity::getStartRequestId)
                        .set(ExecutionAttemptEntity::getStatus, ExecutionAttempt.Status.EXECUTING.name())
                        .set(ExecutionAttemptEntity::getStartRequestId, startRequestId.toString())
                        .set(ExecutionAttemptEntity::getStartPayloadSha256, startPayloadSha256)
                        .set(ExecutionAttemptEntity::getAttemptNo, attemptNo)
                        .set(ExecutionAttemptEntity::getExecutionStartedAt, toLocalDateTime(now))
                        .set(ExecutionAttemptEntity::getUpdatedAt, toLocalDateTime(now))
                        .setSql("revision = revision + 1"));
        if (rows != 1) throw new IllegalStateException("执行尝试未能原子转为 EXECUTING");
        return findById(executionAttemptId).orElseThrow();
    }

    /** 仅在版本未变化且租约确实到期时，将活动 attempt 原子关账。 */
    @Override
    public boolean markExpired(UUID executionAttemptId, long expectedRevision,
                               ExecutionAttempt.Status terminalStatus, Instant now) {
        if (executionAttemptId == null || terminalStatus == null || now == null) {
            throw new IllegalArgumentException("过期 attempt 更新参数不能为空");
        }
        if (terminalStatus != ExecutionAttempt.Status.LEASE_EXPIRED_PRE_START
                && terminalStatus != ExecutionAttempt.Status.WORKER_FAILED
                && terminalStatus != ExecutionAttempt.Status.FENCED) {
            throw new IllegalArgumentException("过期 attempt 终态不合法");
        }
        return executionAttemptMapper.markExpired(
                executionAttemptId.toString(), expectedRevision, terminalStatus.name(),
                toLocalDateTime(now)) == 1;
    }

    /** CAS 保存一条心跳确认，数据库仍会再次检查活动状态、revision 和未过期租约。 */
    @Override
    public boolean markHeartbeat(UUID executionAttemptId, long expectedRevision, long heartbeatSeq,
                                 UUID heartbeatRequestId, Instant heartbeatAt,
                                 Instant leaseExpiresAt) {
        if (executionAttemptId == null || heartbeatRequestId == null || heartbeatAt == null
                || leaseExpiresAt == null || heartbeatSeq < 1 || expectedRevision < 0
                || !leaseExpiresAt.isAfter(heartbeatAt)) {
            throw new IllegalArgumentException("心跳持久化参数无效");
        }
        return executionAttemptMapper.markHeartbeat(
                executionAttemptId.toString(), expectedRevision, heartbeatSeq,
                heartbeatRequestId.toString(), toLocalDateTime(heartbeatAt),
                toLocalDateTime(leaseExpiresAt)) == 1;
    }

    /** 查询已到期的活动租约候选；服务层会在事务内重新锁定并核验。 */
    @Override
    public List<UUID> findExpiredAttemptIds(Instant now, int batchSize) {
        if (now == null || batchSize < 1) {
            throw new IllegalArgumentException("过期 attempt 查询参数无效");
        }
        return executionAttemptMapper.findExpiredIds(toLocalDateTime(now), batchSize)
                .stream()
                .map(UUID::fromString)
                .toList();
    }

    private ExecutionAttemptEntity toEntity(ExecutionAttempt attempt) {
        return ExecutionAttemptEntity.builder()
                .executionAttemptId(attempt.executionAttemptId().toString())
                .evaluationTaskId(attempt.evaluationTaskId().toString())
                .leaseRequestId(attempt.leaseRequestId().toString())
                .leaseEpoch(attempt.leaseEpoch())
                .recoveryGeneration(attempt.recoveryGeneration().toString())
                .workerNodeId(attempt.workerNodeId())
                .workerInstanceId(attempt.workerInstanceId())
                .attemptNo(attempt.attemptNo())
                .retryNo(attempt.retryNo())
                .status(attempt.status().name())
                .leaseGrantedAt(toLocalDateTime(attempt.leaseGrantedAt()))
                .leaseExpiresAt(toLocalDateTime(attempt.leaseExpiresAt()))
                .heartbeatAt(toLocalDateTime(attempt.heartbeatAt()))
                .startRequestId(toString(attempt.startRequestId()))
                .startPayloadSha256(attempt.startPayloadSha256())
                .heartbeatSeq(attempt.heartbeatSeq())
                .lastHeartbeatRequestId(toString(attempt.lastHeartbeatRequestId()))
                .lastHeartbeatResponseExpiresAt(
                        toLocalDateTime(attempt.lastHeartbeatResponseExpiresAt()))
                .executionStartedAt(toLocalDateTime(attempt.executionStartedAt()))
                .finishedAt(toLocalDateTime(attempt.finishedAt()))
                .failureCategory(attempt.failureCategory())
                .failureCode(attempt.failureCode())
                .failureRetryable(attempt.failureRetryable())
                .failureRequestId(toString(attempt.failureRequestId()))
                .resultRequestId(toString(attempt.resultRequestId()))
                .resultDigest(attempt.resultDigest())
                .revision(attempt.revision())
                .createdAt(toLocalDateTime(attempt.createdAt()))
                .updatedAt(toLocalDateTime(attempt.updatedAt()))
                .build();
    }

    private static String toString(java.util.UUID value) {
        return value == null ? null : value.toString();
    }

    private static LocalDateTime toLocalDateTime(java.time.Instant value) {
        return value == null ? null : value.atZone(ZoneOffset.UTC).toLocalDateTime();
    }

    private ExecutionAttempt toDomain(ExecutionAttemptEntity entity) {
        return new ExecutionAttempt(
                UUID.fromString(entity.getExecutionAttemptId()),
                UUID.fromString(entity.getEvaluationTaskId()),
                UUID.fromString(entity.getLeaseRequestId()),
                entity.getLeaseEpoch(),
                UUID.fromString(entity.getRecoveryGeneration()),
                entity.getWorkerNodeId(),
                entity.getWorkerInstanceId(),
                entity.getAttemptNo(),
                entity.getRetryNo(),
                ExecutionAttempt.Status.valueOf(entity.getStatus()),
                toInstant(entity.getLeaseGrantedAt()),
                toInstant(entity.getLeaseExpiresAt()),
                toInstant(entity.getHeartbeatAt()),
                parseUuid(entity.getStartRequestId()),
                entity.getStartPayloadSha256(),
                entity.getHeartbeatSeq(),
                parseUuid(entity.getLastHeartbeatRequestId()),
                toInstant(entity.getLastHeartbeatResponseExpiresAt()),
                toInstant(entity.getExecutionStartedAt()),
                toInstant(entity.getFinishedAt()),
                entity.getFailureCategory(),
                entity.getFailureCode(),
                entity.getFailureRetryable(),
                parseUuid(entity.getFailureRequestId()),
                parseUuid(entity.getResultRequestId()),
                entity.getResultDigest(),
                entity.getRevision(),
                toInstant(entity.getCreatedAt()),
                toInstant(entity.getUpdatedAt())
        );
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static UUID parseUuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }
}

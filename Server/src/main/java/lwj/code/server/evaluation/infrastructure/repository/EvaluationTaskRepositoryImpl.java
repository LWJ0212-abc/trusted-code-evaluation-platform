package lwj.code.server.evaluation.infrastructure.repository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lwj.code.server.evaluation.api.dto.EvaluationTaskWorkerFactResponse;
import lwj.code.server.evaluation.application.EvaluationTaskRepository;
import lwj.code.server.evaluation.application.model.EvaluationTaskWorkerFact;
import lwj.code.server.shared.error.ApplicationException;
import lwj.code.server.shared.error.ErrorCode;
import lwj.code.server.submission.domain.EvaluationTask;
import lwj.code.server.submission.domain.EvaluationTaskStatus;
import lwj.code.server.submission.infrastructure.persistence.entity.EvaluationTaskEntity;
import lwj.code.server.submission.infrastructure.persistence.mapper.EvaluationTaskMapper;
import org.springframework.stereotype.Repository;

import java.util.UUID;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Repository
@Slf4j
@RequiredArgsConstructor
public class EvaluationTaskRepositoryImpl implements EvaluationTaskRepository {

    private final EvaluationTaskMapper evaluationTaskMapper;


    /**
     * @param task 待保存的评测任务对象
     */
    @Override
    public EvaluationTask save(EvaluationTask task) {
        if (task==null){
            throw new IllegalArgumentException("评测任务不能为空");
        }
        EvaluationTaskEntity entity=toEntity(task);
        int rows = evaluationTaskMapper.insert(entity);
        if (rows != 1) {
            throw new IllegalStateException("插入评估任务失败");
        }
        return task;
    }


    public EvaluationTaskEntity toEntity(EvaluationTask task){
        return EvaluationTaskEntity.builder()
                .evaluationTaskId(task.evaluationTaskId())
                .submissionId(task.submissionId())
                .assignmentId(task.assignmentId())
                .studentId(task.studentId())
                .contentVersion(task.contentVersion())
                .status(task.status().toString())
                .revision(task.revision())
                .attemptCount(task.attemptCount())
                .createdAt(task.createdAt())
                .updatedAt(task.updatedAt())
                .currentExecutionAttemptId(task.currentExecutionAttemptId())
                .recoveryGeneration(task.recoveryGeneration())
                .leaseEpoch(task.leaseEpoch())
                .executionAttemptCount(task.executionAttemptCount())
                .maxExecutionAttempts(task.maxExecutionAttempts())
                .preExecutionFailureCount(task.preExecutionFailureCount())
                .maxPreExecutionFailures(task.maxPreExecutionFailures())
                .executionPolicyVersion(task.executionPolicyVersion())
                .availableAt(task.availableAt())
                .version(task.version())
                .build();
    }

    @Override
    public EvaluationTaskWorkerFact getWorkerFact(UUID evaluationTaskId) {
        //* 参数检验
        if (evaluationTaskId == null ) {
            throw new IllegalArgumentException("EvaluationTaskId 不能为空");
        }
        //*获取entity
        EvaluationTaskEntity entity = evaluationTaskMapper.selectById(evaluationTaskId.toString());
        if (entity == null) {
            throw new ApplicationException(
                    ErrorCode.RESOURCE_NOT_ACCESSIBLE,
                    "评测任务不存在",
                    false
            );
        }

        return EvaluationTaskWorkerFact.builder()
                .evaluationTaskId(entity.getEvaluationTaskId())
                .submissionId(entity.getSubmissionId())
                .contentVersion(entity.getContentVersion())
                .revision(entity.getRevision())
                .status(EvaluationTaskStatus.valueOf(entity.getStatus()))
                .build();
    }

    @Override
    public EvaluationTask findByIdForUpdate(UUID evaluationTaskId) {
        if (evaluationTaskId==null){
            throw new IllegalArgumentException("当前评价任务id不能为空");
        }
        EvaluationTaskEntity entity=evaluationTaskMapper.findByIdForUpdate(evaluationTaskId.toString());
        if (entity==null){
            throw new IllegalStateException("不存在相关评价任务");
        }
        return toDomain(entity);
    }

    @Override
    public java.util.Optional<EvaluationTask> findOptionalByIdForUpdate(UUID evaluationTaskId) {
        if (evaluationTaskId == null) {
            throw new IllegalArgumentException("当前评价任务id不能为空");
        }
        EvaluationTaskEntity entity = evaluationTaskMapper.findByIdForUpdate(evaluationTaskId.toString());
        return entity == null ? java.util.Optional.empty() : java.util.Optional.of(toDomain(entity));
    }

    @Override
    public void markLeased(
            UUID evaluationTaskId,
            UUID executionAttemptId,
            long nextLeaseEpoch,
            UUID recoveryGeneration,
            Instant now
    ) {
        if (evaluationTaskId == null || executionAttemptId == null
                || recoveryGeneration == null || now == null) {
            throw new IllegalArgumentException("授予任务参数不能为空");
        }

        int rows = evaluationTaskMapper.update(
                null,
                Wrappers.<EvaluationTaskEntity>lambdaUpdate()
                        .eq(EvaluationTaskEntity::getEvaluationTaskId,
                                evaluationTaskId.toString())
                        .eq(EvaluationTaskEntity::getStatus,
                                EvaluationTaskStatus.PENDING.name())
                        .set(EvaluationTaskEntity::getStatus,
                                EvaluationTaskStatus.LEASED.name())
                        .set(EvaluationTaskEntity::getCurrentExecutionAttemptId,
                                executionAttemptId.toString())
                        .set(EvaluationTaskEntity::getLeaseEpoch,
                                nextLeaseEpoch)
                        .set(EvaluationTaskEntity::getRecoveryGeneration,
                                recoveryGeneration.toString())
                        .set(EvaluationTaskEntity::getUpdatedAt,
                                LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                        .setSql("version = version + 1")
        );

        if (rows != 1) {
            throw new IllegalStateException("评测任务未能更新为 LEASED");
        }
    }

    @Override
    public void markExecuting(UUID evaluationTaskId, UUID executionAttemptId,
                              int expectedExecutionAttemptCount, Instant now) {
        int rows = evaluationTaskMapper.update(null,
                Wrappers.<EvaluationTaskEntity>lambdaUpdate()
                        .eq(EvaluationTaskEntity::getEvaluationTaskId, evaluationTaskId.toString())
                        .eq(EvaluationTaskEntity::getStatus, EvaluationTaskStatus.LEASED.name())
                        .eq(EvaluationTaskEntity::getCurrentExecutionAttemptId, executionAttemptId.toString())
                        .eq(EvaluationTaskEntity::getExecutionAttemptCount, expectedExecutionAttemptCount)
                        .set(EvaluationTaskEntity::getStatus, EvaluationTaskStatus.EXECUTING.name())
                        .set(EvaluationTaskEntity::getExecutionAttemptCount, expectedExecutionAttemptCount + 1)
                        .set(EvaluationTaskEntity::getAttemptCount, expectedExecutionAttemptCount + 1)
                        .set(EvaluationTaskEntity::getUpdatedAt, LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                        .setSql("revision = revision + 1, version = version + 1"));
        if (rows != 1) throw new IllegalStateException("评测任务未能原子转为 EXECUTING");
    }

    /**
     * 关闭已经过期的当前 attempt，并按任务预算安排重试或进入死信。
     * 更新使用任务版本和当前 attempt 指针双重 fencing，防止旧 attempt 清理新任务状态。
     */
    @Override
    public boolean closeExpiredAttempt(EvaluationTask task, UUID executionAttemptId,
                                       boolean preStart, Instant now, Instant retryAt) {
        if (task == null || executionAttemptId == null || now == null || retryAt == null) {
            throw new IllegalArgumentException("过期 attempt 关闭参数不能为空");
        }
        if (!executionAttemptId.toString().equals(task.currentExecutionAttemptId())
                || (task.status() != EvaluationTaskStatus.LEASED
                && task.status() != EvaluationTaskStatus.EXECUTING)) {
            return false;
        }

        int preExecutionFailures = task.preExecutionFailureCount();
        EvaluationTaskStatus nextStatus;
        if (preStart) {
            preExecutionFailures++;
            boolean budgetExhausted = task.maxPreExecutionFailures() != null
                    && preExecutionFailures >= task.maxPreExecutionFailures();
            nextStatus = budgetExhausted
                    ? EvaluationTaskStatus.DEAD_LETTER
                    : EvaluationTaskStatus.RETRYING;
        } else {
            boolean budgetExhausted = task.maxExecutionAttempts() != null
                    && task.executionAttemptCount() >= task.maxExecutionAttempts();
            nextStatus = budgetExhausted
                    ? EvaluationTaskStatus.DEAD_LETTER
                    : EvaluationTaskStatus.RETRYING;
        }

        int rows = evaluationTaskMapper.closeExpiredAttempt(
                task.evaluationTaskId(), executionAttemptId.toString(), nextStatus.name(),
                preExecutionFailures, LocalDateTime.ofInstant(retryAt, ZoneOffset.UTC),
                LocalDateTime.ofInstant(now, ZoneOffset.UTC), task.version());
        return rows == 1;
    }

    private EvaluationTask toDomain(EvaluationTaskEntity entity) {
        return EvaluationTask.builder()
                .evaluationTaskId(entity.getEvaluationTaskId())
                .submissionId(entity.getSubmissionId())
                .assignmentId(entity.getAssignmentId())
                .studentId(entity.getStudentId())
                .contentVersion(entity.getContentVersion())
                .status(EvaluationTaskStatus.valueOf(entity.getStatus()))
                .revision(entity.getRevision())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .currentExecutionAttemptId(entity.getCurrentExecutionAttemptId())
                .recoveryGeneration(entity.getRecoveryGeneration())
                .leaseEpoch(entity.getLeaseEpoch())
                .executionAttemptCount(entity.getExecutionAttemptCount())
                .maxExecutionAttempts(entity.getMaxExecutionAttempts())
                .preExecutionFailureCount(entity.getPreExecutionFailureCount())
                .maxPreExecutionFailures(entity.getMaxPreExecutionFailures())
                .executionPolicyVersion(entity.getExecutionPolicyVersion())
                .availableAt(entity.getAvailableAt())
                .version(entity.getVersion())
                .build();

    }


}

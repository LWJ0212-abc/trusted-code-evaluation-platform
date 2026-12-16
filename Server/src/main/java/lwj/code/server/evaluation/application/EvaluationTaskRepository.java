package lwj.code.server.evaluation.application;

import lwj.code.server.evaluation.application.model.EvaluationTaskWorkerFact;
import lwj.code.server.submission.domain.EvaluationTask;

import java.time.Instant;
import java.util.UUID;

public interface EvaluationTaskRepository {
    /**
     * 新增评测任务
     *
     * @param task 待新增的评测任务对象
     * @return 已新增的评测任务对象
     */
    EvaluationTask save(EvaluationTask task);
    EvaluationTaskWorkerFact getWorkerFact(UUID evaluationTaskId);

    EvaluationTask findByIdForUpdate(UUID uuid);

    /** Lock a task when present without conflating absence with storage failures. */
    java.util.Optional<EvaluationTask> findOptionalByIdForUpdate(UUID uuid);

    void markLeased(UUID uuid, UUID executionAttemptId, long nextLeaseEpoch, UUID recoveryGeneration, Instant now);

    void markExecuting(UUID evaluationTaskId, UUID executionAttemptId,
                       int expectedExecutionAttemptCount, Instant now);

    /** 关闭过期 attempt 并清空 current pointer；预算决定 RETRYING 或 DEAD_LETTER。 */
    boolean closeExpiredAttempt(EvaluationTask task, UUID executionAttemptId,
                                boolean preStart, Instant now, Instant retryAt);
}

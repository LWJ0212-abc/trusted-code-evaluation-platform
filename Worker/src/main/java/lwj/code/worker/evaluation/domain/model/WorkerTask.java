package lwj.code.worker.evaluation.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Worker 自己登记并等待调度的评测任务，不代表 Server 侧任务事实。 */
public record WorkerTask(
        UUID workerTaskId,
        UUID evaluationTaskId,
        UUID submissionId,
        UUID contentVersion,
        UUID batchId,
        UUID sourceEventId,
        long aggregateRevision,
        Status status,
        Instant availableAt,
        Instant createdAt,
        Instant updatedAt,
        long version
) {
    public WorkerTask {
        Objects.requireNonNull(workerTaskId, "workerTaskId 不能为空");
        Objects.requireNonNull(evaluationTaskId, "evaluationTaskId 不能为空");
        Objects.requireNonNull(submissionId, "submissionId 不能为空");
        Objects.requireNonNull(contentVersion, "contentVersion 不能为空");
        Objects.requireNonNull(sourceEventId, "sourceEventId 不能为空");
        if (aggregateRevision < 0) {
            throw new IllegalArgumentException("aggregateRevision 不能为负数");
        }
        Objects.requireNonNull(status, "status 不能为空");
        Objects.requireNonNull(availableAt, "availableAt 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        Objects.requireNonNull(updatedAt, "updatedAt 不能为空");
        if (version < 0) {
            throw new IllegalArgumentException("version 不能为负数");
        }
    }

    public enum Status {
        RECEIVED,
        QUEUED
    }
}

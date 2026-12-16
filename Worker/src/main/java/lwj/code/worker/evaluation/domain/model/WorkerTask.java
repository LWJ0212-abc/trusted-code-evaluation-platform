package lwj.code.worker.evaluation.domain.model;

import lwj.code.worker.evaluation.domain.EvaluationTaskStatusEnum;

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
        EvaluationTaskStatusEnum status,
        Instant availableAt,
        Instant createdAt,
        Instant updatedAt,
        long version,
        Long serverTaskRevision,
        UUID leaseRequestId,
        Instant leaseRequestStartedAt,
        String lastErrorCategory,
        String lastErrorCode,
        String language,
        String sourceSha256,
        long sourceSizeBytes
) {
    /** Compatibility constructor for the M0-B Inbox consumer. */
    public WorkerTask(
            UUID workerTaskId,
            UUID evaluationTaskId,
            UUID submissionId,
            UUID contentVersion,
            UUID batchId,
            UUID sourceEventId,
            long aggregateRevision,
            EvaluationTaskStatusEnum status,
            Instant availableAt,
            Instant createdAt,
            Instant updatedAt,
            long version
    ) {
        this(workerTaskId, evaluationTaskId, submissionId, contentVersion, batchId,
                sourceEventId, aggregateRevision, status, availableAt, createdAt,
                updatedAt, version, null, null, null, null, null, "JAVA", null, 0L);
    }

    /** 保留旧测试与迁移代码的构造签名；生产接收流程必须使用含 Server 语言事实的构造器。 */
    public WorkerTask(UUID workerTaskId, UUID evaluationTaskId, UUID submissionId, UUID contentVersion,
                      UUID batchId, UUID sourceEventId, long aggregateRevision,
                      EvaluationTaskStatusEnum status, Instant availableAt, Instant createdAt,
                      Instant updatedAt, long version, Long serverTaskRevision, UUID leaseRequestId,
                      Instant leaseRequestStartedAt, String lastErrorCategory, String lastErrorCode) {
        this(workerTaskId, evaluationTaskId, submissionId, contentVersion, batchId, sourceEventId,
                aggregateRevision, status, availableAt, createdAt, updatedAt, version,
                serverTaskRevision, leaseRequestId, leaseRequestStartedAt, lastErrorCategory,
                lastErrorCode, "JAVA", null, 0L);
    }

    public WorkerTask(UUID workerTaskId, UUID evaluationTaskId, UUID submissionId, UUID contentVersion,
                      UUID batchId, UUID sourceEventId, long aggregateRevision,
                      EvaluationTaskStatusEnum status, Instant availableAt, Instant createdAt,
                      Instant updatedAt, long version, Long serverTaskRevision, UUID leaseRequestId,
                      Instant leaseRequestStartedAt, String lastErrorCategory, String lastErrorCode,
                      String language) {
        this(workerTaskId, evaluationTaskId, submissionId, contentVersion, batchId, sourceEventId,
                aggregateRevision, status, availableAt, createdAt, updatedAt, version,
                serverTaskRevision, leaseRequestId, leaseRequestStartedAt, lastErrorCategory,
                lastErrorCode, language, null, 0L);
    }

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
        if (sourceSizeBytes < 0) throw new IllegalArgumentException("sourceSizeBytes 不能为负数");
        if (serverTaskRevision != null && serverTaskRevision < 0) {
            throw new IllegalArgumentException("serverTaskRevision 不能为负数");
        }
    }

    /** Source compatibility for callers that used the pre-C1 nested status name. */
    public static final class Status {
        private Status() {
        }

        public static final EvaluationTaskStatusEnum RECEIVED = EvaluationTaskStatusEnum.RECEIVED;
        public static final EvaluationTaskStatusEnum QUEUED = EvaluationTaskStatusEnum.QUEUED;
    }

}

package lwj.code.worker.evaluation.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lwj.code.worker.evaluation.domain.model.WorkerTask;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Worker 本地评测任务接收记录。
 *
 * <p>该实体只映射 Worker 自己的调度记录，不代表 Server 侧评测任务事实。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName("worker_task")
public class WorkerTaskEntity {

    /** Worker 数据库中的本地任务记录 ID。 */
    @TableId(value = "worker_task_id", type = IdType.INPUT)
    private String workerTaskId;

    /** Server 权威评测任务 ID，不表示 Worker 创建了 Server 任务。 */
    @TableField("evaluation_task_id")
    private String evaluationTaskId;

    /** 该评测任务关联的 Server 提交 ID。 */
    @TableField("submission_id")
    private String submissionId;

    /** Worker 后续执行时必须使用的内容版本。 */
    @TableField("content_version")
    private String contentVersion;

    /** 可选的批次 ID。 */
    @TableField("batch_id")
    private String batchId;

    /** 创建本地任务记录的源事件 ID。 */
    @TableField("source_event_id")
    private String sourceEventId;

    /** Worker 核验时对应的 Server 任务版本。 */
    @TableField("aggregate_revision")
    private Long aggregateRevision;

    /** Worker 本地任务接收或调度状态。 */
    @TableField("status")
    private String status;

    /** 本地任务可被调度领取的时间。 */
    @TableField("available_at")
    private LocalDateTime availableAt;

    /** 本地任务记录创建时间。 */
    @TableField("created_at")
    private LocalDateTime createdAt;

    /** 本地任务记录最后更新时间。 */
    @TableField("updated_at")
    private LocalDateTime updatedAt;

    /** 本地记录的乐观锁版本。 */
    @TableField("version")
    private Long version;

    public static WorkerTaskEntity fromDomain(WorkerTask task) {
        return WorkerTaskEntity.builder()
                .workerTaskId(task.workerTaskId().toString())
                .evaluationTaskId(task.evaluationTaskId().toString())
                .submissionId(task.submissionId().toString())
                .contentVersion(task.contentVersion().toString())
                .batchId(task.batchId() == null ? null : task.batchId().toString())
                .sourceEventId(task.sourceEventId().toString())
                .aggregateRevision(task.aggregateRevision())
                .status(task.status().name())
                .availableAt(LocalDateTime.ofInstant(task.availableAt(), ZoneOffset.UTC))
                .createdAt(LocalDateTime.ofInstant(task.createdAt(), ZoneOffset.UTC))
                .updatedAt(LocalDateTime.ofInstant(task.updatedAt(), ZoneOffset.UTC))
                .version(task.version())
                .build();
    }

    public WorkerTask toDomain() {
        return new WorkerTask(
                UUID.fromString(workerTaskId),
                UUID.fromString(evaluationTaskId),
                UUID.fromString(submissionId),
                UUID.fromString(contentVersion),
                batchId == null ? null : UUID.fromString(batchId),
                UUID.fromString(sourceEventId),
                aggregateRevision,
                WorkerTask.Status.valueOf(status),
                availableAt.toInstant(ZoneOffset.UTC),
                createdAt.toInstant(ZoneOffset.UTC),
                updatedAt.toInstant(ZoneOffset.UTC),
                version
        );
    }
}

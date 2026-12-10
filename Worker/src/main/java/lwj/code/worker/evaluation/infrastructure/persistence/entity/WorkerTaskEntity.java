package lwj.code.worker.evaluation.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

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

    @TableId(value = "worker_task_id", type = IdType.INPUT)
    private String workerTaskId;

    @TableField("evaluation_task_id")
    private String evaluationTaskId;

    @TableField("submission_id")
    private String submissionId;

    @TableField("content_version")
    private String contentVersion;

    @TableField("batch_id")
    private String batchId;

    @TableField("source_event_id")
    private String sourceEventId;

    @TableField("aggregate_revision")
    private Long aggregateRevision;

    @TableField("status")
    private String status;

    @TableField("available_at")
    private LocalDateTime availableAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;

    @TableField("version")
    private Long version;
}

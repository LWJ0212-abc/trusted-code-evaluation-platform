package lwj.code.server.submission.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 评测任务实体类
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
@TableName("evaluation_task")
public class EvaluationTaskEntity {

    /**
     * 任务 UUID
     */
    @TableId(value = "evaluation_task_id",type = IdType.INPUT)
    private String evaluationTaskId;

    /**
     * 关联提交
     */
    @TableField("submission_id")
    private String submissionId;

    /**
     * 作业 ID
     */
    @TableField("assignment_id")
    private String assignmentId;

    /**
     * 提交人 ID，和数据库列名一致
     */
    @TableField("student_id")
    private String studentId;

    /**
     * 本次评测使用的内容版本
     */
    @TableField("content_version")
    private String contentVersion;

    /**
     * 任务状态 (对应 EvaluationTaskStatus 枚举)
     */
    @TableField("status")
    private String status;

    /**
     * 并发版本，也是事件 aggregate_revision 来源（使用 @Version 实现乐观锁）
     */
    @Version
    @TableField("revision")
    private Long revision;

    /**
     * 已启动的执行次数
     */
    @TableField("attempt_count")
    private Integer attemptCount;

    /**
     * 创建时间
     */
    @TableField("created_at")
    private LocalDateTime createdAt;

    /**
     * 更新时间
     */
    @TableField("updated_at")
    private LocalDateTime updatedAt;

    /** 当前有效执行尝试 ID；租约结束后由 Server 清空。 */
    @TableField("current_execution_attempt_id")
    private String currentExecutionAttemptId;

    /** 数据库恢复后轮换的 fencing 代次。 */
    @TableField("recovery_generation")
    private String recoveryGeneration;

    /** 每次新租约严格递增的栅栏代次。 */
    @TableField("lease_epoch")
    private Long leaseEpoch;

    /** 已获准启动代码的执行次数。 */
    @TableField("execution_attempt_count")
    private Integer executionAttemptCount;

    /** 当前任务允许的最大代码执行次数。 */
    @TableField("max_execution_attempts")
    private Integer maxExecutionAttempts;

    /** 未启动代码前租约失败次数。 */
    @TableField("pre_execution_failure_count")
    private Integer preExecutionFailureCount;

    /** 当前任务允许的最大预执行失败次数。 */
    @TableField("max_pre_execution_failures")
    private Integer maxPreExecutionFailures;

    /** 创建任务时冻结的执行策略版本。 */
    @TableField("execution_policy_version")
    private String executionPolicyVersion;

    /** Server 允许任务再次领取的时间。 */
    @TableField("available_at")
    private LocalDateTime availableAt;

    /** Server 任务行的乐观锁版本。 */
    @TableField("version")
    private Long version;

}

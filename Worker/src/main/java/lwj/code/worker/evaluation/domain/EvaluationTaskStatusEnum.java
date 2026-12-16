package lwj.code.worker.evaluation.domain;

/**
 * 评测任务在 Worker 侧使用的完整生命周期状态。
 *
 * <p>该枚举描述状态机语义，不代表当前数据库表允许持久化的全部状态。
 * 任务持久化、调度租约和 attempt 状态需要按对应阶段的数据库迁移逐步启用。</p>
 */
public enum EvaluationTaskStatusEnum {
    /** Inbox 与 task 在阶段 B 同一事务刚提交，尚未进入调度队列。 */
    RECEIVED,

    /** 本地认为可申请租约；仍须 Server 再次原子确认可运行。 */
    QUEUED,

    /**
     * 本地 CAS 已取得派发权并持有 {@code lease_request_id}，Server 响应可能未知。
     * 同一请求只使用同一个 ID 重试。
     */
    LEASE_REQUESTED,

    /**
     * Server 已授予当前租约，Worker 已将授权和 attempt 镜像持久化；执行环境尚未获准运行用户代码。
     */
    LEASED,

    /** Server 已接受 start 授权，Worker 才可启动或继续本 attempt 的不可信代码。 */
    EXECUTING,

    /**
     * 可信结果已在本地或对象存储稳定保存，正在向结果服务提交。
     * 网络重试复用同一个 attempt 和结果摘要。
     */
    RESULT_PENDING,

    /** Server 已确认接收结果；Worker 不再执行此任务。 */
    RESULT_REPORTED,

    /**
     * attempt 失败已在本地持久化，但 Server 尚未确认失败或重试决策。
     * 使用同一个 failure request ID 重试，期间不得新领任务。
     */
    FAILURE_PENDING,

    /** 当前 attempt 已因可重试的基础设施故障结束，等待 Server 给出的下次允许时间。 */
    RETRY_WAIT,

    /** Server 判定执行预算或 pre-execution 故障预算耗尽，等待人工或授权恢复。 */
    DEAD_LETTER,

    /**
     * Server 已成功原子取消尚未被新租约取得的任务；正在运行的本地资源仍须停止和清理。
     */
    CANCELLED,

    /** Server 明确告知任务已被后继任务或批次替代；旧 attempt 全部 fenced。 */
    SUPERSEDED
}

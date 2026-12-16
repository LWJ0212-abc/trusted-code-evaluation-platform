package lwj.code.server.evaluation.application;


import lwj.code.server.evaluation.domain.LeaseRegistrationResult;
import lwj.code.server.evaluation.domain.RegisterLeaseRequestCmd;
import lwj.code.server.evaluation.domain.CancelLeaseCommand;
import lwj.code.server.evaluation.domain.GrantLeaseCommand;
import lwj.code.server.evaluation.domain.LeaseGrantResult;
import lwj.code.server.evaluation.domain.LeaseRequestView;
import lwj.code.server.evaluation.domain.ReclaimExpiredLeasesCommand;
import lwj.code.server.evaluation.application.model.ExecutionStartFact;
import lwj.code.server.evaluation.application.command.StartExecutionCommand;
import lwj.code.server.evaluation.application.command.HeartbeatCommand;
import lwj.code.server.evaluation.application.command.AuthorizeSourceDownloadCommand;
import lwj.code.server.evaluation.application.model.HeartbeatFact;

import java.util.Optional;
import java.util.UUID;
import java.time.Instant;

/**
 * 租约任务控制
 */
public interface TaskLeaseService {
    /**
     * 登记 Worker 的租约请求。
     *
     * <p>实现必须按 leaseRequestId 保证幂等：首次登记返回 created=true，
     * 相同请求重放返回 created=false，参数不一致时抛出幂等冲突异常。</p>
     */
    LeaseRegistrationResult registerLeaseRequest(RegisterLeaseRequestCmd cmd);

    /**
     * 查询租约请求状态。
     *
     * <p>该查询用于 Worker 在网络超时或进程恢复后确认 Server 是否已经登记、
     * 授予或拒绝请求；不会返回 lease token 或 token 摘要。</p>
     */
    default Optional<LeaseRequestView> findLeaseRequestByIdempotencyKey(
            UUID leaseRequestId
    ) {
        throw new UnsupportedOperationException(
                "租约请求状态查询尚未实现"
        );
    }

    /**
     * 原子授予租约并创建执行尝试。
     *
     * <p>实现必须在同一事务内锁定评测任务和 OPEN 租约请求，检查请求未过期，
     * 更新任务与请求状态，并创建 execution_attempt。</p>
     */
    default LeaseGrantResult grantLease(GrantLeaseCommand cmd) {
        throw new UnsupportedOperationException(
                "租约授予尚未实现"
        );
    }

    /**
     * 取消尚未授予的租约请求。
     *
     * <p>重复取消应保持幂等；已经授予的租约不能被普通取消请求覆盖。</p>
     */
    default void cancelLease(CancelLeaseCommand cmd) {
        throw new UnsupportedOperationException(
                "租约取消尚未实现"
        );
    }

    /**
     * 回收已过期且仍处于 OPEN 状态的租约请求。
     *
     * @return 本次实际回收的请求数量
     */
    default int reclaimExpiredLeases(ReclaimExpiredLeasesCommand cmd) {
        throw new UnsupportedOperationException(
                "过期租约回收尚未实现"
        );
    }

    /** 原子确认一次执行开始；相同 startRequestId 必须幂等返回。 */
    default ExecutionStartFact startExecution(StartExecutionCommand cmd) {
        throw new UnsupportedOperationException("执行开始尚未实现");
    }

    /** 校验当前 fencing 凭据并以连续序号幂等续租。 */
    default HeartbeatFact heartbeat(HeartbeatCommand cmd) {
        throw new UnsupportedOperationException("执行心跳尚未实现");
    }

    /** 校验当前有效租约，授权 Worker 读取该任务绑定的不可变源码快照。 */
    default void authorizeSourceDownload(AuthorizeSourceDownloadCommand cmd) {
        throw new UnsupportedOperationException("源码下载授权尚未实现");
    }

    /** 回收已过期的活动 attempt，并按 Server 预算进入 RETRYING/DEAD_LETTER。 */
    default int reclaimExpiredAttempts(Instant now, int batchSize) {
        throw new UnsupportedOperationException("执行尝试过期回收尚未实现");
    }

}

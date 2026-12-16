package lwj.code.server.evaluation.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * 登记 Worker 租约请求的应用层命令。
 *
 * leaseToken 只在应用层短暂存在，用于计算摘要；
 * 不应保存到领域对象、数据库或响应中。
 */
public record RegisterLeaseRequestCmd(
        /** Server 评测任务 ID。 */
        UUID evaluationTaskId,

        /** 幂等请求 ID，同时对应 Idempotency-Key。 */
        UUID leaseRequestId,

        /** Worker 节点 ID。 */
        String workerNodeId,

        /** Worker 实例 ID。 */
        String workerInstanceId,

        /** Worker 提供的原始租约令牌。 */
        String leaseToken
) {
    public RegisterLeaseRequestCmd {
        Objects.requireNonNull(evaluationTaskId, "evaluationTaskId 不能为空");
        Objects.requireNonNull(leaseRequestId, "leaseRequestId 不能为空");

        requireText(workerNodeId, "workerNodeId");
        requireText(workerInstanceId, "workerInstanceId");
        requireText(leaseToken, "leaseToken");
    }

    private static void requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
    }
}

package lwj.code.worker.evaluation.infrastructure.messaging;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** {@code evaluation.requested} v1 事件的业务载荷。 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationRequestedPayload(
        /** Server 已受理提交的标识。 */
        String submissionId,
        /** Server 已创建的评测任务标识。 */
        String evaluationTaskId,
        /** 此任务对应的不可变作业内容版本。 */
        String contentVersion,
        /** 所属批次标识；普通提交时可以为空。 */
        String batchId
) {
}

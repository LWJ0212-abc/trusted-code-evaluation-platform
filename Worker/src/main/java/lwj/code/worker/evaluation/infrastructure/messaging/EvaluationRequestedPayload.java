package lwj.code.worker.evaluation.infrastructure.messaging;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** Payload for the {@code evaluation.requested} v1 event. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationRequestedPayload(
        String submissionId,
        String evaluationTaskId,
        String contentVersion,
        String batchId
) {
}

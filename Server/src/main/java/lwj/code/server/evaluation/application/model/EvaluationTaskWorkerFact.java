package lwj.code.server.evaluation.application.model;

import lombok.Builder;
import lwj.code.server.submission.domain.EvaluationTaskStatus;

@Builder
public record EvaluationTaskWorkerFact(
        String evaluationTaskId,
        String submissionId,
        String contentVersion,
        long revision,
        EvaluationTaskStatus status
) {
}

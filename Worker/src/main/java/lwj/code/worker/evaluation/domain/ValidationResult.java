package lwj.code.worker.evaluation.domain;

import lombok.Builder;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedEvent;

@Builder
public record ValidationResult(
        EvaluationRequestedEvent event,
        String payloadSha256
) {}

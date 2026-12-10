package lwj.code.worker.evaluation.api.dto;

import lombok.Builder;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;


@Builder
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TaskFact(
        String evaluationTaskId,
        String submissionId,
        String contentVersion,
        String revision,
        String status,
        boolean workerReceivable
) {

}

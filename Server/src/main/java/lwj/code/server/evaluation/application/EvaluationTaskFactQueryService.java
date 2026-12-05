package lwj.code.server.evaluation.application;

import lwj.code.server.evaluation.api.dto.EvaluationTaskWorkerFactResponse;

import java.util.UUID;

public interface EvaluationTaskFactQueryService {
    EvaluationTaskWorkerFactResponse getWorkerFact(UUID evaluationTaskId);
}

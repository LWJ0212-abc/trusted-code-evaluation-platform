package lwj.code.server.evaluation.application;

import lwj.code.server.evaluation.application.model.EvaluationTaskWorkerFact;
import lwj.code.server.submission.domain.EvaluationTask;

import java.util.UUID;

public interface EvaluationTaskRepository {
    /**
     * 新增评测任务
     *
     * @param task 待新增的评测任务对象
     * @return 已新增的评测任务对象
     */
    EvaluationTask save(EvaluationTask task);
    EvaluationTaskWorkerFact getWorkerFact(UUID evaluationTaskId);
}

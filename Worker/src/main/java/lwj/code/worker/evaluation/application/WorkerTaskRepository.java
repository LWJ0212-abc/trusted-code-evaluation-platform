package lwj.code.worker.evaluation.application;

import lwj.code.worker.evaluation.domain.model.WorkerTask;

import java.util.Optional;

public interface WorkerTaskRepository {
    Optional<WorkerTask> findByEvaluationTaskId(String evaluationTaskId);

    Optional<WorkerTask> findBySourceEventId(String sourceEventId);

    void insert(WorkerTask task);
}

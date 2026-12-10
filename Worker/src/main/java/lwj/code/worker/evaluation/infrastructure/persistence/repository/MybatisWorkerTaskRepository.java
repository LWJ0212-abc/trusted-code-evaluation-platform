package lwj.code.worker.evaluation.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lwj.code.worker.evaluation.application.WorkerTaskRepository;
import lwj.code.worker.evaluation.domain.model.WorkerTask;
import lwj.code.worker.evaluation.infrastructure.persistence.entity.WorkerTaskEntity;
import lwj.code.worker.evaluation.infrastructure.persistence.mapper.WorkerTaskMapper;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class MybatisWorkerTaskRepository implements WorkerTaskRepository {
    private final WorkerTaskMapper mapper;

    public MybatisWorkerTaskRepository(WorkerTaskMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<WorkerTask> findByEvaluationTaskId(String evaluationTaskId) {
        return findOne("evaluation_task_id", evaluationTaskId);
    }

    @Override
    public Optional<WorkerTask> findBySourceEventId(String sourceEventId) {
        return findOne("source_event_id", sourceEventId);
    }

    @Override
    public void insert(WorkerTask task) {
        int inserted = mapper.insert(WorkerTaskEntity.fromDomain(task));
        if (inserted != 1) {
            throw new IllegalStateException("Worker task 未能成功写入");
        }
    }

    private Optional<WorkerTask> findOne(String column, String value) {
        QueryWrapper<WorkerTaskEntity> query = new QueryWrapper<>();
        query.eq(column, value);
        WorkerTaskEntity entity = mapper.selectOne(query);
        return Optional.ofNullable(entity).map(WorkerTaskEntity::toDomain);
    }
}

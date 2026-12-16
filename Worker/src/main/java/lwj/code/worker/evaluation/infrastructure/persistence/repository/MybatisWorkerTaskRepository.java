package lwj.code.worker.evaluation.infrastructure.persistence.repository;

import lwj.code.worker.evaluation.application.port.out.WorkerTaskRepository;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lwj.code.worker.evaluation.application.port.out.WorkerTaskRepository;
import lwj.code.worker.evaluation.domain.model.WorkerTask;
import lwj.code.worker.evaluation.infrastructure.persistence.entity.WorkerTaskEntity;
import lwj.code.worker.evaluation.infrastructure.persistence.mapper.WorkerTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class MybatisWorkerTaskRepository implements WorkerTaskRepository {
    private final WorkerTaskMapper mapper;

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

    @Override
    public Optional<WorkerTask> findByWorkerTaskId(UUID workerTaskId) {
        if (workerTaskId == null) {
            throw new IllegalArgumentException("workerTaskId 不能为空");
        }
        return Optional.ofNullable(mapper.selectById(workerTaskId.toString()))
                .map(WorkerTaskEntity::toDomain);
    }

    @Override
    public boolean markLeased(UUID workerTaskId, long expectedVersion, UUID leaseRequestId, Instant updatedAt) {
        if (workerTaskId == null || leaseRequestId == null || updatedAt == null || expectedVersion < 0) {
            throw new IllegalArgumentException("markLeased 参数无效");
        }
        return mapper.markLeased(workerTaskId.toString(), expectedVersion,
                leaseRequestId.toString(), toUtc(updatedAt)) == 1;
    }

    @Override
    public List<WorkerTask> findReceivedCandidates(Instant availableBefore, int limit) {
        return findCandidates("RECEIVED", availableBefore, limit);
    }

    @Override
    public List<WorkerTask> findQueuedCandidates(Instant availableBefore, int limit) {
        return findCandidates("QUEUED", availableBefore, limit);
    }

    @Override
    public List<WorkerTask> findLeaseRequestedCandidates(Instant startedBefore, int limit) {
        if (startedBefore == null || limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("startedBefore 和 limit 参数无效");
        }
        return mapper.findLeaseRequestedCandidates(toUtc(startedBefore), limit).stream()
                .map(WorkerTaskEntity::toDomain).toList();
    }

    @Override
    public boolean clearLeaseRequestAndRequeue(UUID workerTaskId, long expectedVersion,
                                                UUID leaseRequestId, Instant updatedAt) {
        if (workerTaskId == null || leaseRequestId == null || updatedAt == null || expectedVersion < 0) {
            throw new IllegalArgumentException("clearLeaseRequestAndRequeue 参数无效");
        }
        return mapper.clearLeaseRequestAndRequeue(workerTaskId.toString(), expectedVersion,
                leaseRequestId.toString(), toUtc(updatedAt)) == 1;
    }

    @Override
    public boolean finishLeaseRequest(UUID workerTaskId, long expectedVersion, UUID leaseRequestId,
                                      lwj.code.worker.evaluation.domain.EvaluationTaskStatusEnum terminalStatus,
                                      Instant updatedAt) {
        if (workerTaskId == null || leaseRequestId == null || terminalStatus == null || updatedAt == null
                || expectedVersion < 0) {
            throw new IllegalArgumentException("finishLeaseRequest 参数无效");
        }
        if (terminalStatus != lwj.code.worker.evaluation.domain.EvaluationTaskStatusEnum.CANCELLED
                && terminalStatus != lwj.code.worker.evaluation.domain.EvaluationTaskStatusEnum.SUPERSEDED) {
            throw new IllegalArgumentException("finishLeaseRequest 只允许 CANCELLED 或 SUPERSEDED");
        }
        return mapper.finishLeaseRequest(workerTaskId.toString(), expectedVersion,
                leaseRequestId.toString(), terminalStatus.name(), toUtc(updatedAt)) == 1;
    }

    @Override
    public boolean enqueueIfVersion(UUID workerTaskId, long expectedVersion, Instant updatedAt) {
        if (workerTaskId == null || updatedAt == null || expectedVersion < 0) {
            throw new IllegalArgumentException("enqueueIfVersion 参数无效");
        }
        return mapper.enqueueIfVersion(workerTaskId.toString(), expectedVersion, toUtc(updatedAt)) == 1;
    }

    /**
     * 将本地任务从 QUEUED 原子推进到 LEASE_REQUESTED。
     * Mapper 返回 1 才表示 claim 成功；返回 0 表示 CAS 条件未命中。
     */
    @Override
    public boolean claimForLeaseRequest(UUID workerTaskId, long expectedVersion,
                                        UUID leaseRequestId, Instant startedAt) {
        if (workerTaskId == null || leaseRequestId == null || startedAt == null) {
            throw new IllegalArgumentException("workerTaskId、leaseRequestId 和 startedAt 不能为空");
        }
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("expectedVersion 不能为负数");
        }
        int updated = mapper.claimForLeaseRequest(
                workerTaskId.toString(),
                expectedVersion,
                leaseRequestId.toString(),
                toUtc(startedAt));
        return updated == 1;
    }

    /**
     * 执行状态和本地 version 的条件更新，返回数据库实际影响行数是否为 1。
     */
    @Override
    public boolean updateStatusIfVersion(UUID workerTaskId,
                                         lwj.code.worker.evaluation.domain.EvaluationTaskStatusEnum expectedStatus,
                                         long expectedVersion,
                                         lwj.code.worker.evaluation.domain.EvaluationTaskStatusEnum newStatus,
                                         Instant updatedAt) {
        if (workerTaskId == null || expectedStatus == null || newStatus == null || updatedAt == null) {
            throw new IllegalArgumentException("状态更新参数不能为空");
        }
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("expectedVersion 不能为负数");
        }
        int updated = mapper.updateStatusIfVersion(
                workerTaskId.toString(),
                expectedStatus.name(),
                expectedVersion,
                newStatus.name(),
                toUtc(updatedAt));
        return updated == 1;
    }

    private LocalDateTime toUtc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private Optional<WorkerTask> findOne(String column, String value) {
        QueryWrapper<WorkerTaskEntity> query = new QueryWrapper<>();
        query.eq(column, value);
        WorkerTaskEntity entity = mapper.selectOne(query);
        return Optional.ofNullable(entity).map(WorkerTaskEntity::toDomain);
    }

    private List<WorkerTask> findCandidates(String status, Instant availableBefore, int limit) {
        if (availableBefore == null || limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("availableBefore 和 limit 参数无效");
        }
        return mapper.findCandidates(status, toUtc(availableBefore), limit).stream()
                .map(WorkerTaskEntity::toDomain)
                .toList();
    }
}

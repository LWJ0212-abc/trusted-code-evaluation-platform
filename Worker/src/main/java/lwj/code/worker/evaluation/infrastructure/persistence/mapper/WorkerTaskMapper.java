package lwj.code.worker.evaluation.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import lwj.code.worker.evaluation.infrastructure.persistence.entity.WorkerTaskEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface WorkerTaskMapper extends BaseMapper<WorkerTaskEntity> {

    @org.apache.ibatis.annotations.Select("""
            SELECT * FROM worker_task
             WHERE status = #{status}
               AND available_at <= #{availableBefore}
             ORDER BY available_at, created_at, worker_task_id
             LIMIT #{limit}
            """)
    List<WorkerTaskEntity> findCandidates(@Param("status") String status,
                                          @Param("availableBefore") LocalDateTime availableBefore,
                                          @Param("limit") int limit);

    @org.apache.ibatis.annotations.Select("""
            SELECT * FROM worker_task
             WHERE status = 'LEASE_REQUESTED'
               AND lease_request_started_at <= #{startedBefore}
             ORDER BY lease_request_started_at, created_at, worker_task_id
             LIMIT #{limit}
            """)
    List<WorkerTaskEntity> findLeaseRequestedCandidates(@Param("startedBefore") LocalDateTime startedBefore,
                                                         @Param("limit") int limit);

    @Update("""
            UPDATE worker_task
               SET status = 'QUEUED',
                   version = version + 1,
                   updated_at = #{updatedAt}
             WHERE worker_task_id = #{workerTaskId}
               AND status = 'RECEIVED'
               AND version = #{expectedVersion}
            """)
    int enqueueIfVersion(@Param("workerTaskId") String workerTaskId,
                         @Param("expectedVersion") long expectedVersion,
                         @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 数据库层 CAS：只有仍为 QUEUED 且 version 未变化的任务才能被本线程 claim。
     * 影响行数为 0 时，调用方必须放弃本次派发并重新读取任务事实。
     */
    @Update("""
            UPDATE worker_task
               SET status = 'LEASE_REQUESTED',
                   lease_request_id = #{leaseRequestId},
                   lease_request_started_at = #{startedAt},
                   version = version + 1,
                   updated_at = #{startedAt}
             WHERE worker_task_id = #{workerTaskId}
               AND status = 'QUEUED'
               AND version = #{expectedVersion}
            """)
    int claimForLeaseRequest(@Param("workerTaskId") String workerTaskId,
                             @Param("expectedVersion") long expectedVersion,
                             @Param("leaseRequestId") String leaseRequestId,
                             @Param("startedAt") LocalDateTime startedAt);

    /**
     * 通用的版本条件状态更新。状态和 version 都参与 WHERE 条件，防止旧读覆盖新状态。
     */
    @Update("""
            UPDATE worker_task
               SET status = #{newStatus},
                   version = version + 1,
                   updated_at = #{updatedAt}
             WHERE worker_task_id = #{workerTaskId}
               AND status = #{expectedStatus}
               AND version = #{expectedVersion}
            """)
    int updateStatusIfVersion(@Param("workerTaskId") String workerTaskId,
                              @Param("expectedStatus") String expectedStatus,
                              @Param("expectedVersion") long expectedVersion,
                              @Param("newStatus") String newStatus,
                              @Param("updatedAt") LocalDateTime updatedAt);

    @Update("""
            UPDATE worker_task
               SET status = 'LEASED',
                   lease_request_started_at = NULL,
                   version = version + 1,
                   updated_at = #{updatedAt}
             WHERE worker_task_id = #{workerTaskId}
               AND status = 'LEASE_REQUESTED'
               AND lease_request_id = #{leaseRequestId}
               AND version = #{expectedVersion}
            """)
    int markLeased(@Param("workerTaskId") String workerTaskId,
                   @Param("expectedVersion") long expectedVersion,
                   @Param("leaseRequestId") String leaseRequestId,
                   @Param("updatedAt") LocalDateTime updatedAt);

    @Update("""
            UPDATE worker_task
               SET status = 'QUEUED', lease_request_id = NULL,
                   lease_request_started_at = NULL, version = version + 1,
                   updated_at = #{updatedAt}
             WHERE worker_task_id = #{workerTaskId}
               AND status = 'LEASE_REQUESTED'
               AND lease_request_id = #{leaseRequestId}
               AND version = #{expectedVersion}
            """)
    int clearLeaseRequestAndRequeue(@Param("workerTaskId") String workerTaskId,
                                    @Param("expectedVersion") long expectedVersion,
                                    @Param("leaseRequestId") String leaseRequestId,
                                    @Param("updatedAt") LocalDateTime updatedAt);

    @Update("""
            UPDATE worker_task
               SET status = #{terminalStatus}, lease_request_id = NULL,
                   lease_request_started_at = NULL, version = version + 1,
                   updated_at = #{updatedAt}
             WHERE worker_task_id = #{workerTaskId}
               AND status = 'LEASE_REQUESTED'
               AND lease_request_id = #{leaseRequestId}
               AND version = #{expectedVersion}
            """)
    int finishLeaseRequest(@Param("workerTaskId") String workerTaskId,
                           @Param("expectedVersion") long expectedVersion,
                           @Param("leaseRequestId") String leaseRequestId,
                           @Param("terminalStatus") String terminalStatus,
                           @Param("updatedAt") LocalDateTime updatedAt);

}

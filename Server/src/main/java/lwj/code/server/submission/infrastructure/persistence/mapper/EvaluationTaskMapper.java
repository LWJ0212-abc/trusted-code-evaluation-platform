package lwj.code.server.submission.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import lwj.code.server.submission.infrastructure.persistence.entity.EvaluationTaskEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import java.time.LocalDateTime;

public interface EvaluationTaskMapper extends BaseMapper<EvaluationTaskEntity> {

    @Select("select * from evaluation_task where evaluation_task_id=#{evaluationTaskId} for update")
    EvaluationTaskEntity findByIdForUpdate(
            @Param("evaluationTaskId") String taskId
    );

    @Update("""
        update evaluation_task set status=#{status}, current_execution_attempt_id=null,
        pre_execution_failure_count=#{preFailureCount}, available_at=#{availableAt},
        revision=revision+1, version=version+1, updated_at=#{now}
        where evaluation_task_id=#{taskId} and current_execution_attempt_id=#{attemptId}
          and status in ('LEASED','EXECUTING') and version=#{version}
        """)
    int closeExpiredAttempt(@Param("taskId") String taskId, @Param("attemptId") String attemptId,
                            @Param("status") String status,
                            @Param("preFailureCount") int preFailureCount,
                            @Param("availableAt") LocalDateTime availableAt,
                            @Param("now") LocalDateTime now, @Param("version") long version);
}

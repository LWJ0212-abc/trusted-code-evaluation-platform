package lwj.code.worker.evaluation.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import lwj.code.worker.evaluation.infrastructure.persistence.entity.WorkerTaskEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface WorkerTaskMapper extends BaseMapper<WorkerTaskEntity> {
}

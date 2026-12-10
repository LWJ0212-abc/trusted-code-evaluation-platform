package lwj.code.worker.evaluation.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import lwj.code.worker.evaluation.infrastructure.persistence.entity.InboxEventEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface InboxEventMapper extends BaseMapper<InboxEventEntity> {
}

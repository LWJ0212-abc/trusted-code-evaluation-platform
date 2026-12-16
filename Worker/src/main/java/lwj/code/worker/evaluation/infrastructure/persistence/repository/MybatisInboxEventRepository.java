package lwj.code.worker.evaluation.infrastructure.persistence.repository;

import lwj.code.worker.evaluation.application.port.out.InboxEventRepository;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import lwj.code.worker.evaluation.application.port.out.InboxEventRepository;
import lwj.code.worker.evaluation.domain.model.InboxEvent;
import lwj.code.worker.evaluation.infrastructure.persistence.entity.InboxEventEntity;
import lwj.code.worker.evaluation.infrastructure.persistence.mapper.InboxEventMapper;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class MybatisInboxEventRepository implements InboxEventRepository {
    private final InboxEventMapper mapper;

    @Override
    public Optional<InboxEvent> findByConsumerAndEventId(String consumerName, String eventId) {
        QueryWrapper<InboxEventEntity> query = new QueryWrapper<>();
        query.eq("consumer_name", consumerName)
                .eq("event_id", eventId);

        InboxEventEntity entity = mapper.selectOne(query);
        return Optional.ofNullable(entity).map(InboxEventEntity::toDomain);
    }

    @Override
    public void insert(InboxEvent event) {
        int inserted = mapper.insert(InboxEventEntity.fromDomain(event));
        if (inserted != 1) {
            throw new IllegalStateException("Inbox event 未能成功写入");
        }
    }
}

package lwj.code.worker.evaluation.application;

import lwj.code.worker.evaluation.domain.model.InboxEvent;

import java.util.Optional;

public interface InboxEventRepository {
    Optional<InboxEvent> findByConsumerAndEventId(String consumerName, String eventId);

    void insert(InboxEvent event);
}

package lwj.code.server.outbox.application;

import lwj.code.server.outbox.domain.OutboxEvent;
import lwj.code.server.outbox.domain.PublishResult;

public interface OutboxMessagePublisher {
    PublishResult publish(OutboxEvent event);
}

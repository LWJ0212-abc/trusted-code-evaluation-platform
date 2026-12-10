package lwj.code.worker.evaluation.application;

import lwj.code.worker.evaluation.application.exception.InboxEventConflictException;
import lwj.code.worker.evaluation.domain.model.InboxEvent;
import lwj.code.worker.evaluation.domain.model.WorkerTask;
import lwj.code.worker.evaluation.infrastructure.messaging.EvaluationRequestedEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Atomically records the Inbox event and its local schedulable task. */
@Service
public class EvaluationTaskReceiver {
    private final InboxEventRepository inboxEventRepository;
    private final WorkerTaskRepository workerTaskRepository;
    private final String consumerName;

    public EvaluationTaskReceiver(
            InboxEventRepository inboxEventRepository,
            WorkerTaskRepository workerTaskRepository,
            @Value("${tcep.worker.consumer-name}") String consumerName
    ) {
        this.inboxEventRepository = inboxEventRepository;
        this.workerTaskRepository = workerTaskRepository;
        this.consumerName = consumerName;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReceiveResult receive(EvaluationRequestedEvent event, String payloadSha256) {
        Objects.requireNonNull(event, "event 不能为空");
        Objects.requireNonNull(event.payload(), "event.payload 不能为空");

        Optional<InboxEvent> inbox = inboxEventRepository.findByConsumerAndEventId(
                consumerName, event.eventId());
        if (inbox.isPresent()) {
            if (!inbox.get().payloadSha256().equals(payloadSha256)) {
                throw new InboxEventConflictException(
                        "相同 event_id 对应不同 payload: " + event.eventId());
            }
            return ReceiveResult.DUPLICATE_EVENT;
        }

        UUID evaluationTaskId = UUID.fromString(event.payload().evaluationTaskId());
        UUID submissionId = UUID.fromString(event.payload().submissionId());
        UUID contentVersion = UUID.fromString(event.payload().contentVersion());
        UUID batchId = event.payload().batchId() == null
                ? null
                : UUID.fromString(event.payload().batchId());
        long revision = Long.parseLong(event.aggregateRevision());
        Instant now = Instant.now();

        InboxEvent newInboxEvent = new InboxEvent(
                consumerName,
                UUID.fromString(event.eventId()),
                event.eventType(),
                event.schemaVersion(),
                UUID.fromString(event.aggregateId()),
                revision,
                event.traceId(),
                Instant.parse(event.occurredAt()),
                payloadSha256,
                now
        );

        Optional<WorkerTask> existingTask = workerTaskRepository.findByEvaluationTaskId(
                evaluationTaskId.toString());
        if (existingTask.isPresent()) {
            WorkerTask task = existingTask.get();
            if (!task.submissionId().equals(submissionId)
                    || !task.contentVersion().equals(contentVersion)
                    || !Objects.equals(task.batchId(), batchId)
                    || task.aggregateRevision() != revision) {
                throw new InboxEventConflictException(
                        "evaluation_task_id 已登记，但引用事实不一致: " + evaluationTaskId);
            }
            if (insertInboxOrDetectDuplicate(newInboxEvent, payloadSha256)) {
                return ReceiveResult.DUPLICATE_EVENT;
            }
            return ReceiveResult.TASK_ALREADY_REGISTERED;
        }

        WorkerTask newTask = new WorkerTask(
                UUID.randomUUID(),
                evaluationTaskId,
                submissionId,
                contentVersion,
                batchId,
                UUID.fromString(event.eventId()),
                revision,
                WorkerTask.Status.RECEIVED,
                now,
                now,
                now,
                0L
        );

        // The transaction boundary ensures an insert failure rolls back both records.
        if (insertInboxOrDetectDuplicate(newInboxEvent, payloadSha256)) {
            return ReceiveResult.DUPLICATE_EVENT;
        }
        workerTaskRepository.insert(newTask);
        return ReceiveResult.RECEIVED;
    }

    /**
     * The first Inbox lookup is a normal consistent read. Two concurrent consumers can both
     * observe no row, so the unique key remains the final arbiter. READ_COMMITTED ensures the
     * duplicate loser sees the committed winner when it performs the follow-up lookup.
     */
    private boolean insertInboxOrDetectDuplicate(InboxEvent event, String payloadSha256) {
        try {
            inboxEventRepository.insert(event);
            return false;
        } catch (DuplicateKeyException duplicateKey) {
            InboxEvent existing = inboxEventRepository.findByConsumerAndEventId(
                            event.consumerName(), event.eventId().toString())
                    .orElseThrow(() -> duplicateKey);
            if (!existing.payloadSha256().equals(payloadSha256)) {
                throw new InboxEventConflictException(
                        "相同 event_id 对应不同 payload: " + event.eventId());
            }
            return true;
        }
    }

    public enum ReceiveResult {
        RECEIVED,
        DUPLICATE_EVENT,
        TASK_ALREADY_REGISTERED
    }
}

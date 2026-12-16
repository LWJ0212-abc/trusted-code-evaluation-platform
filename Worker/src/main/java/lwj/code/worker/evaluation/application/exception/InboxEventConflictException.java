package lwj.code.worker.evaluation.application.exception;

/** Inbox 的 event ID 已存在，但对应 payload 或任务引用事实不一致。 */
public class InboxEventConflictException extends RuntimeException {
    public InboxEventConflictException(String message) {
        super(message);
    }
}

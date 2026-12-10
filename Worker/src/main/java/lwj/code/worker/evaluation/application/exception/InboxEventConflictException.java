package lwj.code.worker.evaluation.application.exception;

public class InboxEventConflictException extends RuntimeException {
    public InboxEventConflictException(String message) {
        super(message);
    }
}

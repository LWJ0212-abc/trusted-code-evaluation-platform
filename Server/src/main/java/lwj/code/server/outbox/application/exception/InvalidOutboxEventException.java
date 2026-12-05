package lwj.code.server.outbox.application.exception;

public class InvalidOutboxEventException extends RuntimeException {
    public InvalidOutboxEventException(String message) {
        super(message);
    }
}

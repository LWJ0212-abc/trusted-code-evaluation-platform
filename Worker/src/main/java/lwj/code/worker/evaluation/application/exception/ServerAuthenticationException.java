package lwj.code.worker.evaluation.application.exception;

public class ServerAuthenticationException extends RuntimeException {
    public ServerAuthenticationException(String message, Throwable cause) {
        super(message, cause);
    }
}
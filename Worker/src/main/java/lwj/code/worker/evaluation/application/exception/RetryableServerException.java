package lwj.code.worker.evaluation.application.exception;

public class RetryableServerException extends RuntimeException{
    public RetryableServerException(String message, Throwable cause){
        super(message, cause);
    }
}

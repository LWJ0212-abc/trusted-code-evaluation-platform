package lwj.code.worker.evaluation.application.exception;

public class PermanentMessageException extends RuntimeException{
    public PermanentMessageException(String message,Throwable cause){
        super(message, cause);
    }
}

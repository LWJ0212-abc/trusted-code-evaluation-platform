package lwj.code.worker.evaluation.application.exception;

/** 消息或 Server 事实永久无效，消费端不应对该消息无限重试。 */
public class PermanentMessageException extends RuntimeException{
    public PermanentMessageException(String message,Throwable cause){
        super(message, cause);
    }
}

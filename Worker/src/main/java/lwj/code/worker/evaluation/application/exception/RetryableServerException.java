package lwj.code.worker.evaluation.application.exception;

/** Server 暂时不可用或恢复闸门关闭，消息可由监听器策略稍后重试。 */
public class RetryableServerException extends RuntimeException{
    public RetryableServerException(String message){ super(message); }
    public RetryableServerException(String message, Throwable cause){
        super(message, cause);
    }
}

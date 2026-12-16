package lwj.code.worker.evaluation.application.exception;

/** RabbitMQ 事件与 Server 权威任务事实不匹配，不能创建本地任务。 */
public class TaskFactMismatchException extends  RuntimeException{
    public TaskFactMismatchException(String message){
        super(message);
    }
}

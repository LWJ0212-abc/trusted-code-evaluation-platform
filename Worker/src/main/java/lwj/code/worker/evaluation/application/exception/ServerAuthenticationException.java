package lwj.code.worker.evaluation.application.exception;

/** Worker 到 Server 的认证或授权失败；用于区分网络重试错误与配置错误。 */
public class ServerAuthenticationException extends RuntimeException {
    public ServerAuthenticationException(String message, Throwable cause) {
        super(message, cause);
    }
}

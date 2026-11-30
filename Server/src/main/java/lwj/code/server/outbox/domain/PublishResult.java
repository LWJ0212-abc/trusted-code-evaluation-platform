package lwj.code.server.outbox.domain;

public record PublishResult(
        boolean success,
        String brokerMessageId,
        String routeInfo,
        //*失败
        PublishFailure failure
) {

    public PublishResult {
        if (success && failure != null) {
            throw new IllegalArgumentException(
                    "发布成功时 failure 必须为空"
            );
        }
        if (!success && failure == null) {
            throw new IllegalArgumentException(
                    "发布失败时 failure 不能为空"
            );
        }
    }
    public static PublishResult success(
            String brokerMessageId,
            String routeInfo
    ) {
        return new PublishResult(
                true,
                brokerMessageId,
                routeInfo,
                null
        );
    }

    public static PublishResult failure(
            String brokerMessageId,
            String routeInfo,
            PublishFailure failure
    ) {
        return new PublishResult(
                false,
                brokerMessageId,
                routeInfo,
                failure
        );
    }

    public record PublishFailure(
            String code,
            String reason,
            Exception originalException
    ){
    }
}

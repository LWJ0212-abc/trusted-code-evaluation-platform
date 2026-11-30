package lwj.code.server.outbox.domain;

public enum OutboxEventType {
    EVALUATION_REQUESTED("evaluation.requested");

    private final String value;

    OutboxEventType(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static OutboxEventType fromValue(String value) {
        for (OutboxEventType type : values()) {
            if (type.value.equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("未知的 Outbox 事件类型: " + value);
    }
}



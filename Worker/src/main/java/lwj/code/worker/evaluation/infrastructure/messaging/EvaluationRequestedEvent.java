package lwj.code.worker.evaluation.infrastructure.messaging;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** Envelope for the {@code evaluation.requested} v1 event. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationRequestedEvent(
        String eventId,
        String eventType,
        int schemaVersion,
        String occurredAt,
        String aggregateId,
        String aggregateRevision,
        String traceId,
        EvaluationRequestedPayload payload
) {
    public static final String EVENT_TYPE = "evaluation.requested";
    public static final int SCHEMA_VERSION = 1;
}

package lwj.code.server.evaluation.api.dto;

import java.time.Instant;
import java.util.UUID;

public record LeaseRequestResponse(
        UUID leaseRequestId,
        UUID evaluationTaskId,
        String workerNodeId,
        String workerInstanceId,
        String status,
        UUID executionAttemptId,
        Long leaseEpoch,
        UUID recoveryGeneration,
        Integer attemptNo,
        Integer retryNo,
        Instant leaseGrantedAt,
        Instant leaseExpiresAt,
        Instant expiresAt,
        Instant createdAt
) {
    public LeaseRequestResponse(UUID leaseRequestId, UUID evaluationTaskId, String workerNodeId,
                                String workerInstanceId, String status, Instant expiresAt, Instant createdAt) {
        this(leaseRequestId, evaluationTaskId, workerNodeId, workerInstanceId, status,
                null, null, null, null, null, null, null, expiresAt, createdAt);
    }
}

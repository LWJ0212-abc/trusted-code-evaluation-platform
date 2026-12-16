package lwj.code.server.evaluation.application;

import lwj.code.server.evaluation.domain.LeaseRequest;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface LeaseRequestRepository {

    Optional<LeaseRequest> findByLeaseRequestId(UUID uuid);

    LeaseRequest save(LeaseRequest leaseRequest);

    LeaseRequest findByIdForUpdate(UUID uuid);

    /** Lock a lease request when present without conflating absence with storage failures. */
    Optional<LeaseRequest> findOptionalByIdForUpdate(UUID uuid);

    void markExpired(UUID uuid, Instant now);

    LeaseRequest markGranted(UUID leaseRequestId, UUID executionAttemptId, Instant now);

    LeaseRequest markAbandoned(UUID leaseRequestId, Instant now);

    int reclaimExpired(Instant now, int batchSize);
}

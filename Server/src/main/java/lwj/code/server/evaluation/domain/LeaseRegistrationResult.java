package lwj.code.server.evaluation.domain;

public record LeaseRegistrationResult(
        LeaseRequest leaseRequest,
        boolean created
) {
}

package lwj.code.server.evaluation.api.dto;


import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record RegisterLeaseRequest(
        @NotNull
        UUID leaseRequestId,

        @NotBlank
        String workerNodeId,

        @NotBlank
        String workerInstanceId,

        @NotBlank
        String leaseToken
) {
}
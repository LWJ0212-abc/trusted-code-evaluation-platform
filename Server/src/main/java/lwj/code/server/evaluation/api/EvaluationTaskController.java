package lwj.code.server.evaluation.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lwj.code.server.api.ApiResponse;
import lwj.code.server.api.RequestTraceId;
import lwj.code.server.evaluation.api.dto.EvaluationTaskWorkerFactResponse;
import lwj.code.server.evaluation.api.dto.LeaseGrantResponse;
import lwj.code.server.evaluation.api.dto.LeaseRequestResponse;
import lwj.code.server.evaluation.api.dto.RegisterLeaseRequest;
import lwj.code.server.evaluation.api.dto.StartExecutionRequest;
import lwj.code.server.evaluation.api.dto.ExecutionStartResponse;
import lwj.code.server.evaluation.api.dto.HeartbeatRequest;
import lwj.code.server.evaluation.api.dto.HeartbeatResponse;
import lwj.code.server.evaluation.api.dto.SourceDownloadRequest;
import lwj.code.server.evaluation.application.EvaluationTaskFactQueryService;
import lwj.code.server.evaluation.application.TaskLeaseService;
import lwj.code.server.evaluation.application.EvaluationTaskSourceService;
import lwj.code.server.evaluation.domain.CancelLeaseCommand;
import lwj.code.server.evaluation.domain.GrantLeaseCommand;
import lwj.code.server.evaluation.domain.LeaseGrantResult;
import lwj.code.server.evaluation.domain.LeaseRegistrationResult;
import lwj.code.server.evaluation.domain.LeaseRequest;
import lwj.code.server.evaluation.domain.LeaseRequestView;
import lwj.code.server.evaluation.domain.ReclaimExpiredLeasesCommand;
import lwj.code.server.evaluation.domain.RegisterLeaseRequestCmd;
import lwj.code.server.evaluation.application.command.StartExecutionCommand;
import lwj.code.server.evaluation.application.command.HeartbeatCommand;
import lwj.code.server.evaluation.application.command.AuthorizeSourceDownloadCommand;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/evaluation-tasks")
@Slf4j
@RequiredArgsConstructor
public class EvaluationTaskController {

    private final EvaluationTaskFactQueryService queryService;
    private final RequestTraceId requestTraceId;
    private final Clock clock;
    private final TaskLeaseService taskLeaseService;
    private final EvaluationTaskSourceService sourceService;

    @GetMapping("/{evaluationTaskId}/worker-fact")
    public ApiResponse<EvaluationTaskWorkerFactResponse> getWorkerFact(
            @PathVariable UUID evaluationTaskId,
            HttpServletRequest request
    ){

        String traceId = requestTraceId.getOrCreate(request);
        EvaluationTaskWorkerFactResponse response =
                queryService.getWorkerFact(evaluationTaskId);
        return ApiResponse.success(response, traceId, clock);
    }

    /** Worker 必须提交当前租约凭据，Server 校验栅栏后才返回不可变源码字节。 */
    @PostMapping("/{evaluationTaskId}/source")
    public ResponseEntity<byte[]> getSource(@PathVariable UUID evaluationTaskId,
                                             @Valid @RequestBody SourceDownloadRequest body) {
        taskLeaseService.authorizeSourceDownload(new AuthorizeSourceDownloadCommand(
                evaluationTaskId, body.executionAttemptId(), body.leaseRequestId(), body.leaseEpoch(),
                body.recoveryGeneration(), body.workerNodeId(), body.workerInstanceId(), body.leaseToken()));
        var source = sourceService.download(evaluationTaskId);
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM)
                .header("Cache-Control", "no-store")
                .header("X-Content-SHA256", source.sha256())
                .header("X-Content-Version", source.contentVersion())
                .contentLength(source.bytes().length)
                .body(source.bytes());
    }

    @PostMapping("/{evaluationTaskId}/lease-requests")
    public ResponseEntity<ApiResponse<LeaseRequestResponse>> leaseRequests(
            @Valid @RequestBody RegisterLeaseRequest registerLeaseRequest,
            @PathVariable UUID evaluationTaskId,
            @RequestHeader("Idempotency-Key") UUID leaseRequestId,
            HttpServletRequest request
    ){
        if (!leaseRequestId.equals(registerLeaseRequest.leaseRequestId())) {
            throw new IllegalArgumentException(
                    "Idempotency-Key 必须等于 body.lease_request_id");
        }

        String traceId = requestTraceId.getOrCreate(request);

        RegisterLeaseRequestCmd command = new RegisterLeaseRequestCmd(
                evaluationTaskId,
                registerLeaseRequest.leaseRequestId(),
                registerLeaseRequest.workerNodeId(),
                registerLeaseRequest.workerInstanceId(),
                registerLeaseRequest.leaseToken()
        );

        LeaseRegistrationResult registrationResult= taskLeaseService.registerLeaseRequest(command);
        LeaseRequest leaseRequest=registrationResult.leaseRequest();

        LeaseRequestResponse response=new LeaseRequestResponse(
                leaseRequest.leaseRequestId(),
                leaseRequest.evaluationTaskId(),
                leaseRequest.workerNodeId(),
                leaseRequest.workerInstanceId(),
                leaseRequest.status().name(),
                null, null, null, null, null, null, null,
                leaseRequest.expiresAt(),
                leaseRequest.createdAt()
        );

        ApiResponse<LeaseRequestResponse> body = ApiResponse.of(
                registrationResult.created() ? "CREATED" : "ALREADY_REGISTERED",
                registrationResult.created() ? "租约请求登记成功" : "租约请求已登记",
                response,
                traceId,
                clock,
                false,
                registrationResult.created(),
                leaseRequest.leaseRequestId(),
                List.of()
        );
        return ResponseEntity.status(
                registrationResult.created()
                        ?HttpStatus.CREATED
                        :HttpStatus.OK
                ).body(body);
    }

    /** 查询租约请求当前状态，用于 Worker 超时恢复和幂等确认。 */
    @GetMapping("/{evaluationTaskId}/lease-requests/{leaseRequestId}")
    public ResponseEntity<ApiResponse<LeaseRequestResponse>> getLeaseRequest(
            @PathVariable UUID evaluationTaskId,
            @PathVariable UUID leaseRequestId,
            HttpServletRequest request
    ) {
        String traceId = requestTraceId.getOrCreate(request);
        Optional<LeaseRequestView> result =
                taskLeaseService.findLeaseRequestByIdempotencyKey(
                        leaseRequestId
                );

        if (result.isEmpty()
                || !evaluationTaskId.equals(
                result.get().evaluationTaskId())) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(
                    ApiResponse.<LeaseRequestResponse>of(
                            "LEASE_REQUEST_NOT_FOUND",
                            "租约请求不存在",
                            null,
                            traceId,
                            clock,
                            false,
                            false,
                            leaseRequestId,
                            List.of()
                    )
            );
        }

        LeaseRequestResponse response = toLeaseRequestResponse(result.get());
        return ResponseEntity.ok(
                ApiResponse.success(response, traceId, clock)
        );
    }

    /**
     * 原子授予租约并创建执行尝试。
     * 该端点供 Server 调度控制面调用，Worker 不提交凭据。
     */
    @PostMapping("/{evaluationTaskId}/lease-requests/{leaseRequestId}/grant")
    public ResponseEntity<ApiResponse<LeaseGrantResponse>> grantLease(
            @PathVariable UUID evaluationTaskId,
            @PathVariable UUID leaseRequestId,
            HttpServletRequest request
    ) {
        String traceId = requestTraceId.getOrCreate(request);

        LeaseGrantResult result = taskLeaseService.grantLease(
                new GrantLeaseCommand(
                        evaluationTaskId,
                        leaseRequestId,
                        clock.instant()
                )
        );

        LeaseRequest leaseRequest = result.leaseRequest();
        var attempt = result.executionAttempt();
        LeaseGrantResponse response = new LeaseGrantResponse(
                leaseRequest.leaseRequestId(),
                leaseRequest.evaluationTaskId(),
                attempt.executionAttemptId(),
                attempt.workerNodeId(),
                attempt.workerInstanceId(),
                attempt.status().name(),
                attempt.leaseEpoch(),
                attempt.recoveryGeneration(),
                attempt.attemptNo(),
                attempt.retryNo(),
                attempt.leaseGrantedAt(),
                attempt.leaseExpiresAt()
        );

        return ResponseEntity.ok(
                ApiResponse.success(response, traceId, clock)
        );
    }

    /** 取消尚未授予的租约请求；重复取消保持幂等。 */
    @DeleteMapping("/{evaluationTaskId}/lease-requests/{leaseRequestId}")
    public ResponseEntity<ApiResponse<Void>> cancelLease(
            @PathVariable UUID evaluationTaskId,
            @PathVariable UUID leaseRequestId,
            @RequestParam(required = false) String reason,
            HttpServletRequest request
    ) {
        String traceId = requestTraceId.getOrCreate(request);

        taskLeaseService.cancelLease(
                new CancelLeaseCommand(
                        evaluationTaskId,
                        leaseRequestId,
                        reason
                )
        );

        return ResponseEntity.ok(
                ApiResponse.of(
                        "CANCELLED",
                        "租约请求已取消",
                        null,
                        traceId,
                        clock,
                        false,
                        false,
                        leaseRequestId,
                        List.of()
                )
        );
    }

    /** 批量回收已经超过登记有效期的 OPEN 请求。 */
    @PostMapping("/lease-requests/reclaim-expired")
    public ResponseEntity<ApiResponse<Integer>> reclaimExpiredLeases(
            @RequestParam(defaultValue = "100") int batchSize,
            HttpServletRequest request
    ) {
        String traceId = requestTraceId.getOrCreate(request);

        int reclaimed = taskLeaseService.reclaimExpiredLeases(
                new ReclaimExpiredLeasesCommand(
                        clock.instant(),
                        batchSize
                )
        );

        return ResponseEntity.ok(
                ApiResponse.of(
                        "EXPIRED_LEASES_RECLAIMED",
                        "过期租约回收完成",
                        reclaimed,
                        traceId,
                        clock,
                        false,
                        false,
                        null,
                        List.of()
                )
        );
    }

    /** Worker 在不可信代码启动前取得 Server 权威 start 确认。 */
    @PostMapping("/{evaluationTaskId}/execution-attempts/{executionAttemptId}/start")
    public ResponseEntity<ApiResponse<ExecutionStartResponse>> startExecution(
            @PathVariable UUID evaluationTaskId,
            @PathVariable UUID executionAttemptId,
            @RequestHeader("Idempotency-Key") UUID startRequestId,
            @RequestHeader("X-Lease-Epoch") long leaseEpoch,
            @Valid @RequestBody StartExecutionRequest body,
            HttpServletRequest request
    ) {
        var fact = taskLeaseService.startExecution(new StartExecutionCommand(
                evaluationTaskId, executionAttemptId, body.leaseRequestId(), leaseEpoch,
                body.recoveryGeneration(), startRequestId, body.workerNodeId(),
                body.workerInstanceId(), body.leaseToken(), body.runtimeHandle(), clock.instant()));
        var response = new ExecutionStartResponse(fact.executionAttemptId(), fact.startRequestId(),
                fact.status().name(), fact.attemptNo(), fact.executionStartedAt(),
                fact.leaseExpiresAt(), fact.revision());
        return ResponseEntity.ok(ApiResponse.success(response,
                requestTraceId.getOrCreate(request), clock));
    }

    /** Worker 使用同一幂等 ID 重试未确认的单飞心跳。 */
    @PostMapping("/{evaluationTaskId}/execution-attempts/{executionAttemptId}/heartbeat")
    public ResponseEntity<ApiResponse<HeartbeatResponse>> heartbeat(
            @PathVariable UUID evaluationTaskId,
            @PathVariable UUID executionAttemptId,
            @RequestHeader("Idempotency-Key") UUID heartbeatRequestId,
            @RequestHeader("X-Lease-Epoch") long leaseEpoch,
            @Valid @RequestBody HeartbeatRequest body,
            HttpServletRequest request
    ) {
        var fact = taskLeaseService.heartbeat(new HeartbeatCommand(
                evaluationTaskId, executionAttemptId, body.leaseRequestId(), leaseEpoch,
                body.recoveryGeneration(), heartbeatRequestId, body.heartbeatSeq(),
                body.workerNodeId(), body.workerInstanceId(), body.leaseToken(), clock.instant()));
        var response = new HeartbeatResponse(fact.executionAttemptId(), fact.heartbeatRequestId(),
                fact.heartbeatSeq(), fact.heartbeatAt(), fact.leaseExpiresAt(), fact.revision());
        return ResponseEntity.ok(ApiResponse.success(response,
                requestTraceId.getOrCreate(request), clock));
    }

    private LeaseRequestResponse toLeaseRequestResponse(
            LeaseRequestView view
    ) {
        return new LeaseRequestResponse(
                view.leaseRequestId(),
                view.evaluationTaskId(),
                view.workerNodeId(),
                view.workerInstanceId(),
                view.status().name(),
                view.executionAttemptId(), view.leaseEpoch(), view.recoveryGeneration(),
                view.attemptNo(), view.retryNo(), view.leaseGrantedAt(), view.leaseExpiresAt(),
                view.expiresAt(),
                view.createdAt()
        );
    }

}

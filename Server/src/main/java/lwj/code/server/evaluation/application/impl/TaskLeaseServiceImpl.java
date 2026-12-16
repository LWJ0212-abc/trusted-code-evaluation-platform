package lwj.code.server.evaluation.application.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lwj.code.server.api.UuidGenerator;
import lwj.code.server.evaluation.application.EvaluationTaskRepository;
import lwj.code.server.evaluation.application.ExecutionAttemptRepository;
import lwj.code.server.evaluation.application.LeaseRequestRepository;
import lwj.code.server.evaluation.application.TaskLeaseService;
import lwj.code.server.evaluation.application.command.StartExecutionCommand;
import lwj.code.server.evaluation.application.command.AuthorizeSourceDownloadCommand;
import lwj.code.server.evaluation.application.model.ExecutionStartFact;
import lwj.code.server.evaluation.application.exception.ExecutionStartException;
import lwj.code.server.evaluation.application.model.EvaluationTaskWorkerFact;
import lwj.code.server.evaluation.domain.*;
import lwj.code.server.submission.application.exception.IdempotencyConflictException;
import lwj.code.server.submission.domain.EvaluationTask;
import lwj.code.server.submission.domain.EvaluationTaskStatus;
import lwj.code.server.shared.error.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@RequiredArgsConstructor
@Slf4j
@Service
public class TaskLeaseServiceImpl implements TaskLeaseService {

    private final EvaluationTaskRepository evaluationTaskRepository;
    private final LeaseRequestRepository leaseRepository;
    private final Clock clock;
    private final UuidGenerator uuidGenerator;
    private final ExecutionAttemptRepository executionAttemptRepository;

    @Value("${tcep.lease.request-ttl:PT2M}")
    private Duration leaseRequestTtl;
    @Value("${tcep.lease.duration:PT5M}")
    private Duration leaseDuration;
    /**
     *  原子授予租约并创建执行尝试。
     *      *
     *      * <p>实现必须在同一事务内锁定评测任务和 OPEN 租约请求，检查请求未过期，
     *      * 更新任务与请求状态，并创建 execution_attempt。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public LeaseGrantResult grantLease(GrantLeaseCommand cmd) {
        Objects.requireNonNull(cmd, "授权租约不能为空");

        Instant now = cmd.now();
        // 1. 锁定任务行，防止多个 Worker 同时领取同一个任务
        EvaluationTask task =
                evaluationTaskRepository.findByIdForUpdate(
                        cmd.evaluationTaskId()
                );
        if (task == null) {
            throw new IllegalArgumentException("评测任务不存在");
        }

        // 2. 锁定租约请求。任务和请求始终按相同顺序加锁，避免死锁。
        LeaseRequest request =
                leaseRepository.findByIdForUpdate(
                        cmd.leaseRequestId()
                );

        // 4. 确认租约请求属于当前任务
        if (!request.evaluationTaskId()
                .equals(cmd.evaluationTaskId())) {
            throw new IllegalArgumentException(
                    "租约请求不属于当前评测任务"
            );
        }

        // 3. 已经授予过的同一请求是幂等重放，返回原执行尝试。
        if (request.status() == LeaseRequest.Status.GRANTED
                && request.executionAttemptId() != null
                && task.status() == EvaluationTaskStatus.LEASED
                && request.executionAttemptId().toString()
                .equals(task.currentExecutionAttemptId())) {
            ExecutionAttempt existingAttempt =
                    executionAttemptRepository.findById(
                            request.executionAttemptId()
                    ).orElseThrow(() -> new IllegalStateException(
                            "已授予租约但找不到执行尝试"
                    ));
            return new LeaseGrantResult(request, existingAttempt);
        }

        // 4. 任务只有处于 PENDING 时才允许首次授予租约。
        if (task.status() != EvaluationTaskStatus.PENDING) {
            throw new IllegalStateException("评测任务当前不可授予租约");
        }

        // 5. 只允许 OPEN 请求被授予
        if (request.status() != LeaseRequest.Status.OPEN) {
            throw new IllegalStateException(
                    "租约请求当前状态不可授予"
            );
        }

        // 6. 检查租约登记是否已经过期
        if (!request.expiresAt().isAfter(now)) {
            leaseRepository.markExpired(
                    request.leaseRequestId(),
                    now
            );

            throw new IllegalStateException("租约请求已经过期");
        }
        // 7. 生成新的执行尝试
        UUID executionAttemptId = uuidGenerator.nextUuid7();
        UUID recoveryGeneration = uuidGenerator.nextUuid7();

        long nextLeaseEpoch = task.leaseEpoch() + 1;
        Instant leaseExpiresAt = now.plus(leaseDuration);

        ExecutionAttempt attempt = new ExecutionAttempt(
                executionAttemptId,
                taskId(task),
                request.leaseRequestId(),
                nextLeaseEpoch,
                recoveryGeneration,
                request.workerNodeId(),
                request.workerInstanceId(),

                null, // attemptNo
                0,    // retryNo
                ExecutionAttempt.Status.LEASED,
                now,  // leaseGrantedAt
                leaseExpiresAt,

                null, // heartbeatAt
                null, // startRequestId
                null, // startPayloadSha256
                0,    // heartbeatSeq
                null, // lastHeartbeatRequestId
                null, // lastHeartbeatResponseExpiresAt
                null, // executionStartedAt
                null, // finishedAt
                null, // failureCategory
                null, // failureCode
                null, // failureRetryable
                null, // failureRequestId
                null, // resultRequestId
                null, // resultDigest

                0,    // revision
                now,  // createdAt
                now   // updatedAt
        );

        // 8. 创建执行尝试
        executionAttemptRepository.save(attempt);

        // 9. 更新租约请求状态
        LeaseRequest grantedRequest =
                leaseRepository.markGranted(
                        request.leaseRequestId(),
                        executionAttemptId,
                        now
                );

        // 10. 更新任务状态和租约栅栏信息
        evaluationTaskRepository.markLeased(
                taskId(task),
                executionAttemptId,
                nextLeaseEpoch,
                recoveryGeneration,
                now
        );

        // 11. 三步任意失败都会回滚
        return new LeaseGrantResult(
                grantedRequest,
                attempt
        );
    }

    private UUID taskId(EvaluationTask task) {
        return UUID.fromString(task.evaluationTaskId());
    }

    @Override
    public LeaseRegistrationResult registerLeaseRequest(RegisterLeaseRequestCmd cmd) {
       //*1. 校验命令参数。
        if (cmd==null){
            throw new IllegalArgumentException("租约指令不能为空");
        }
        String tokenHash=sha256(cmd.leaseToken());
        //*2. 根据 leaseRequestId 查询已有请求。
        Optional<LeaseRequest> existing=leaseRepository.findByLeaseRequestId(
                cmd.leaseRequestId()
        );
        //*3. 如果已有请求
        if (existing.isPresent()){
            return verifyIdempotentRequest(existing.get(), cmd, tokenHash);
        }

        EvaluationTaskWorkerFact task =
                evaluationTaskRepository.getWorkerFact(
                        cmd.evaluationTaskId()
                );
        if (task == null) {
            throw new IllegalArgumentException("评测任务不存在");
        }

        if (task.status() != EvaluationTaskStatus.PENDING) {
            throw new IllegalStateException("评测任务当前不可接收租约");
        }

        Instant now = clock.instant();

        LeaseRequest leaseRequest = new LeaseRequest(
                cmd.leaseRequestId(),
                cmd.evaluationTaskId(),
                cmd.workerNodeId(),
                cmd.workerInstanceId(),
                tokenHash,
                LeaseRequest.Status.OPEN,
                null,
                now,
                now,
                now.plus(leaseRequestTtl)
        );

        try {
            LeaseRequest saved = leaseRepository.save(leaseRequest);
            return new LeaseRegistrationResult(saved,true);
        } catch (DuplicateKeyException e) {
            // 处理两个并发请求同时登记同一个 lease_request_id
            LeaseRequest winner =
                    leaseRepository.findByLeaseRequestId(
                            cmd.leaseRequestId()
                    ).orElseThrow(() -> e);

            return verifyIdempotentRequest(winner, cmd, tokenHash);
        }catch (IdempotencyConflictException e){
            throw new IdempotencyConflictException(
                    "lease_request_id 已用于不同的租约请求"
            );
        }
    }

    @Override
    public Optional<LeaseRequestView> findLeaseRequestByIdempotencyKey(UUID leaseRequestId) {
        if (leaseRequestId==null){
            throw new IllegalArgumentException("租约查询id不能为空");
        }
        Optional<LeaseRequest> leaseRequest = leaseRepository.findByLeaseRequestId(leaseRequestId);
        if (leaseRequest.isEmpty()){
            return Optional.empty();
        }
        LeaseRequest request=leaseRequest.get();
        ExecutionAttempt attempt = request.executionAttemptId() == null ? null
                : executionAttemptRepository.findById(request.executionAttemptId()).orElse(null);
        LeaseRequestView view = LeaseRequestView.builder()
                .leaseRequestId(request.leaseRequestId())
                .evaluationTaskId(request.evaluationTaskId())
                .workerNodeId(request.workerNodeId())
                .workerInstanceId(request.workerInstanceId())
                .status(request.status())
                .executionAttemptId(request.executionAttemptId())
                .leaseEpoch(attempt == null ? null : attempt.leaseEpoch())
                .recoveryGeneration(attempt == null ? null : attempt.recoveryGeneration())
                .attemptNo(attempt == null ? null : attempt.attemptNo())
                .retryNo(attempt == null ? null : attempt.retryNo())
                .leaseGrantedAt(attempt == null ? null : attempt.leaseGrantedAt())
                .leaseExpiresAt(attempt == null ? null : attempt.leaseExpiresAt())
                .createdAt(request.createdAt())
                .expiresAt(request.expiresAt())
                .build();

        return Optional.of(view);
    }

    /**
     * 取消尚未授予的租约请求。
     * OPEN 请求转为 ABANDONED；重复取消保持幂等，已授予请求拒绝覆盖。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelLease(CancelLeaseCommand cmd) {
        Objects.requireNonNull(cmd, "取消租约不能为空");

        LeaseRequest request = leaseRepository.findByIdForUpdate(
                cmd.leaseRequestId()
        );
        if (!request.evaluationTaskId().equals(cmd.evaluationTaskId())) {
            throw new IllegalArgumentException("租约请求不属于当前评测任务");
        }

        if (request.status() == LeaseRequest.Status.ABANDONED
                || request.status() == LeaseRequest.Status.EXPIRED
                || request.status() == LeaseRequest.Status.NO_GRANT
                || request.status() == LeaseRequest.Status.REVOKED) {
            return;
        }

        if (request.status() == LeaseRequest.Status.GRANTED) {
            throw new IllegalStateException("已授予的租约不能取消");
        }

        leaseRepository.markAbandoned(
                request.leaseRequestId(),
                clock.instant()
        );
    }

    /** 批量回收已经超过登记有效期且仍为 OPEN 的租约请求。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public int reclaimExpiredLeases(ReclaimExpiredLeasesCommand cmd) {
        Objects.requireNonNull(cmd, "过期租约回收参数不能为空");
        if (cmd.now() == null || cmd.batchSize() < 1) {
            throw new IllegalArgumentException("回收时间和批量大小必须有效");
        }

        return leaseRepository.reclaimExpired(
                cmd.now(),
                cmd.batchSize()
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void authorizeSourceDownload(AuthorizeSourceDownloadCommand cmd) {
        Objects.requireNonNull(cmd, "源码下载授权命令不能为空");
        EvaluationTask task = evaluationTaskRepository.findOptionalByIdForUpdate(cmd.evaluationTaskId())
                .orElseThrow(() -> new ExecutionStartException(ErrorCode.START_FENCING_REJECTED,
                        "当前租约不允许读取源码"));
        ExecutionAttempt attempt = executionAttemptRepository.findOptionalByIdForUpdate(cmd.executionAttemptId())
                .orElseThrow(() -> new ExecutionStartException(ErrorCode.START_FENCING_REJECTED,
                        "当前租约不允许读取源码"));

        boolean currentAttempt = cmd.executionAttemptId().toString().equals(task.currentExecutionAttemptId())
                && attempt.evaluationTaskId().equals(cmd.evaluationTaskId())
                && attempt.leaseRequestId().equals(cmd.leaseRequestId())
                && attempt.leaseEpoch() == cmd.leaseEpoch()
                && task.leaseEpoch() == cmd.leaseEpoch()
                && attempt.recoveryGeneration().equals(cmd.recoveryGeneration())
                && cmd.recoveryGeneration().toString().equals(task.recoveryGeneration())
                && attempt.workerNodeId().equals(cmd.workerNodeId())
                && attempt.workerInstanceId().equals(cmd.workerInstanceId())
                && attempt.status() == ExecutionAttempt.Status.LEASED
                && task.status() == EvaluationTaskStatus.LEASED;
        if (!currentAttempt) {
            throw new ExecutionStartException(ErrorCode.START_FENCING_REJECTED,
                    "当前租约不允许读取源码");
        }

        LeaseRequest request = leaseRepository.findOptionalByIdForUpdate(cmd.leaseRequestId()).orElse(null);
        if (request == null || request.status() != LeaseRequest.Status.GRANTED
                || !request.evaluationTaskId().equals(cmd.evaluationTaskId())
                || !cmd.executionAttemptId().equals(request.executionAttemptId())
                || !request.workerNodeId().equals(cmd.workerNodeId())
                || !request.workerInstanceId().equals(cmd.workerInstanceId())
                || !MessageDigest.isEqual(sha256(cmd.leaseToken()).getBytes(StandardCharsets.US_ASCII),
                        request.leaseTokenHash().getBytes(StandardCharsets.US_ASCII))) {
            throw new ExecutionStartException(ErrorCode.START_LEASE_INVALID, "租约凭证无效");
        }
        if (!attempt.leaseExpiresAt().isAfter(clock.instant())) {
            throw new ExecutionStartException(ErrorCode.START_LEASE_EXPIRED, "租约已过期，不能读取源码");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExecutionStartFact startExecution(StartExecutionCommand cmd) {
        Objects.requireNonNull(cmd, "执行开始命令不能为空");
        EvaluationTask task = evaluationTaskRepository.findOptionalByIdForUpdate(cmd.evaluationTaskId())
                .orElseThrow(() -> startFailure(ErrorCode.START_ATTEMPT_NOT_FOUND,
                        "执行尝试不存在"));
        ExecutionAttempt attempt = executionAttemptRepository.findOptionalByIdForUpdate(cmd.executionAttemptId())
                .orElseThrow(() -> startFailure(ErrorCode.START_ATTEMPT_NOT_FOUND,
                        "执行尝试不存在"));

        if (!attempt.evaluationTaskId().equals(cmd.evaluationTaskId())
                || !attempt.leaseRequestId().equals(cmd.leaseRequestId())
                || !attempt.workerNodeId().equals(cmd.workerNodeId())
                || !attempt.workerInstanceId().equals(cmd.workerInstanceId())
                || attempt.leaseEpoch() != cmd.leaseEpoch()
                || !attempt.recoveryGeneration().equals(cmd.recoveryGeneration())
                || !cmd.executionAttemptId().toString().equals(task.currentExecutionAttemptId())
                || task.leaseEpoch() != cmd.leaseEpoch()
                || !cmd.recoveryGeneration().toString().equals(task.recoveryGeneration())) {
            throw startFailure(ErrorCode.START_FENCING_REJECTED, "当前租约不允许开始执行");
        }

        LeaseRequest request = leaseRepository.findOptionalByIdForUpdate(cmd.leaseRequestId())
                .orElseThrow(() -> startFailure(ErrorCode.START_LEASE_INVALID,
                        "租约凭证无效"));
        if (!request.evaluationTaskId().equals(cmd.evaluationTaskId())
                || request.status() != LeaseRequest.Status.GRANTED
                || request.executionAttemptId() == null
                || !request.executionAttemptId().equals(cmd.executionAttemptId())
                || !request.workerNodeId().equals(cmd.workerNodeId())
                || !request.workerInstanceId().equals(cmd.workerInstanceId())
                || !MessageDigest.isEqual(sha256(cmd.leaseToken()).getBytes(StandardCharsets.US_ASCII),
                                           request.leaseTokenHash().getBytes(StandardCharsets.US_ASCII))) {
            throw startFailure(ErrorCode.START_LEASE_INVALID, "租约凭证无效");
        }

        if (attempt.status() == ExecutionAttempt.Status.EXECUTING) {
            if (!cmd.startRequestId().equals(attempt.startRequestId())) {
                throw new IdempotencyConflictException("attempt 已由不同 start_request_id 启动");
            }
            if (!cmd.payloadSha256().equals(attempt.startPayloadSha256())) {
                throw new IdempotencyConflictException("start_request_id 已用于不同的 start 请求内容");
            }
            return ExecutionStartFact.from(attempt);
        }
        if (attempt.status() != ExecutionAttempt.Status.LEASED
                || task.status() != EvaluationTaskStatus.LEASED) {
            throw startFailure(ErrorCode.START_STATE_CONFLICT, "当前状态不允许开始执行");
        }
        if (!attempt.leaseExpiresAt().isAfter(cmd.now())) {
            throw startFailure(ErrorCode.START_LEASE_EXPIRED, "租约已过期，不能开始执行");
        }
        int currentCount = task.executionAttemptCount();
        if (task.maxExecutionAttempts() != null && currentCount >= task.maxExecutionAttempts()) {
            throw startFailure(ErrorCode.START_ATTEMPT_BUDGET_EXHAUSTED, "执行次数预算已耗尽");
        }
        int attemptNo = currentCount + 1;
        ExecutionAttempt started;
        try {
            started = executionAttemptRepository.markExecuting(
                    cmd.executionAttemptId(), cmd.startRequestId(), cmd.payloadSha256(),
                    attemptNo, cmd.now());
            evaluationTaskRepository.markExecuting(cmd.evaluationTaskId(), cmd.executionAttemptId(),
                    currentCount, cmd.now());
        } catch (IllegalStateException stateUpdateFailed) {
            throw startFailure(ErrorCode.START_STATE_CONFLICT,
                    "执行状态已被并发请求改变");
        }
        return ExecutionStartFact.from(started);
    }

    /**
     * 校验当前租约凭据并按严格连续序号续租。
     * 相同序号和请求 ID 的重试返回已保存的确认事实，不会再次延长租约。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public lwj.code.server.evaluation.application.model.HeartbeatFact heartbeat(
            lwj.code.server.evaluation.application.command.HeartbeatCommand cmd) {
        Objects.requireNonNull(cmd, "执行心跳命令不能为空");

        EvaluationTask task = evaluationTaskRepository.findOptionalByIdForUpdate(cmd.evaluationTaskId())
                .orElseThrow(() -> heartbeatFailure(ErrorCode.HEARTBEAT_FENCING_REJECTED,
                        "当前租约不允许心跳"));
        ExecutionAttempt attempt = executionAttemptRepository.findOptionalByIdForUpdate(cmd.executionAttemptId())
                .orElseThrow(() -> heartbeatFailure(ErrorCode.HEARTBEAT_FENCING_REJECTED,
                        "当前租约不允许心跳"));

        boolean currentAttempt = cmd.executionAttemptId().toString().equals(task.currentExecutionAttemptId())
                && attempt.evaluationTaskId().equals(cmd.evaluationTaskId())
                && task.leaseEpoch() == cmd.leaseEpoch()
                && attempt.leaseEpoch() == cmd.leaseEpoch()
                && cmd.recoveryGeneration().toString().equals(task.recoveryGeneration())
                && attempt.recoveryGeneration().equals(cmd.recoveryGeneration())
                && attempt.workerNodeId().equals(cmd.workerNodeId())
                && attempt.workerInstanceId().equals(cmd.workerInstanceId())
                && (task.status() == EvaluationTaskStatus.LEASED
                || task.status() == EvaluationTaskStatus.EXECUTING)
                && (attempt.status() == ExecutionAttempt.Status.LEASED
                || attempt.status() == ExecutionAttempt.Status.EXECUTING);
        if (!currentAttempt) {
            throw heartbeatFailure(ErrorCode.HEARTBEAT_FENCING_REJECTED,
                    "当前租约不允许心跳");
        }

        LeaseRequest request = leaseRepository.findOptionalByIdForUpdate(cmd.leaseRequestId())
                .orElseThrow(() -> heartbeatFailure(ErrorCode.HEARTBEAT_LEASE_INVALID,
                        "租约凭证无效"));
        if (!request.evaluationTaskId().equals(cmd.evaluationTaskId())
                || request.status() != LeaseRequest.Status.GRANTED
                || !cmd.executionAttemptId().equals(request.executionAttemptId())
                || !request.workerNodeId().equals(cmd.workerNodeId())
                || !request.workerInstanceId().equals(cmd.workerInstanceId())
                || !MessageDigest.isEqual(
                sha256(cmd.leaseToken()).getBytes(StandardCharsets.US_ASCII),
                request.leaseTokenHash().getBytes(StandardCharsets.US_ASCII))) {
            throw heartbeatFailure(ErrorCode.HEARTBEAT_LEASE_INVALID, "租约凭证无效");
        }

        if (!attempt.leaseExpiresAt().isAfter(cmd.now())) {
            throw heartbeatFailure(ErrorCode.HEARTBEAT_LEASE_EXPIRED,
                    "租约已过期，不能通过心跳续租");
        }

        if (cmd.heartbeatSeq() == attempt.heartbeatSeq()) {
            if (cmd.heartbeatRequestId().equals(attempt.lastHeartbeatRequestId())
                    && attempt.lastHeartbeatResponseExpiresAt() != null) {
                return new lwj.code.server.evaluation.application.model.HeartbeatFact(
                        attempt.executionAttemptId(), attempt.lastHeartbeatRequestId(),
                        attempt.heartbeatSeq(), attempt.heartbeatAt(),
                        attempt.lastHeartbeatResponseExpiresAt(), attempt.revision());
            }
            throw heartbeatFailure(ErrorCode.HEARTBEAT_SEQUENCE_CONFLICT,
                    "心跳序号已被其他请求使用");
        }
        if (cmd.heartbeatSeq() != attempt.heartbeatSeq() + 1
                || cmd.heartbeatRequestId().equals(attempt.lastHeartbeatRequestId())) {
            throw heartbeatFailure(ErrorCode.HEARTBEAT_SEQUENCE_CONFLICT,
                    "心跳序号必须连续递增");
        }

        Instant nextExpiry = cmd.now().plus(leaseDuration);
        boolean updated = executionAttemptRepository.markHeartbeat(
                attempt.executionAttemptId(), attempt.revision(), cmd.heartbeatSeq(),
                cmd.heartbeatRequestId(), cmd.now(), nextExpiry);
        if (!updated) {
            throw heartbeatFailure(ErrorCode.HEARTBEAT_SEQUENCE_CONFLICT,
                    "心跳状态已被并发请求改变");
        }
        ExecutionAttempt renewed = executionAttemptRepository.findById(attempt.executionAttemptId())
                .orElseThrow(() -> new IllegalStateException("续租后执行尝试不存在"));
        return new lwj.code.server.evaluation.application.model.HeartbeatFact(
                renewed.executionAttemptId(), renewed.lastHeartbeatRequestId(),
                renewed.heartbeatSeq(), renewed.heartbeatAt(),
                renewed.lastHeartbeatResponseExpiresAt(), renewed.revision());
    }

    /** 扫描并关账已经过期的活动 attempt；每个 attempt 的事实在同一事务提交。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public int reclaimExpiredAttempts(Instant now, int batchSize) {
        if (now == null || batchSize < 1) {
            throw new IllegalArgumentException("过期 attempt 扫描参数无效");
        }
        int closed = 0;
        for (UUID attemptId : executionAttemptRepository.findExpiredAttemptIds(now, batchSize)) {
            Optional<ExecutionAttempt> candidate = executionAttemptRepository.findById(attemptId);
            if (candidate.isEmpty()) {
                continue;
            }
            ExecutionAttempt snapshot = candidate.get();
            EvaluationTask task = evaluationTaskRepository.findOptionalByIdForUpdate(
                    snapshot.evaluationTaskId()).orElse(null);
            ExecutionAttempt attempt = executionAttemptRepository.findOptionalByIdForUpdate(attemptId)
                    .orElse(null);
            if (task == null || attempt == null
                    || (attempt.status() != ExecutionAttempt.Status.LEASED
                    && attempt.status() != ExecutionAttempt.Status.EXECUTING)
                    || attempt.leaseExpiresAt().isAfter(now)) {
                continue;
            }

            boolean preStart = attempt.attemptNo() == null;
            boolean isCurrent = attemptId.toString().equals(task.currentExecutionAttemptId())
                    && task.leaseEpoch() == attempt.leaseEpoch()
                    && attempt.recoveryGeneration().toString().equals(task.recoveryGeneration());
            ExecutionAttempt.Status terminal = !isCurrent
                    ? ExecutionAttempt.Status.FENCED
                    : preStart ? ExecutionAttempt.Status.LEASE_EXPIRED_PRE_START
                    : ExecutionAttempt.Status.WORKER_FAILED;
            if (!executionAttemptRepository.markExpired(
                    attemptId, attempt.revision(), terminal, now)) {
                continue;
            }
            if (isCurrent) {
                boolean taskClosed = evaluationTaskRepository.closeExpiredAttempt(
                        task, attemptId, preStart, now, now.plusSeconds(30));
                if (!taskClosed) {
                    throw new IllegalStateException("过期 attempt 已关账但任务状态更新失败");
                }
            }
            closed++;
        }
        return closed;
    }

    private static lwj.code.server.evaluation.application.exception.HeartbeatException heartbeatFailure(
            ErrorCode code, String safeMessage) {
        return new lwj.code.server.evaluation.application.exception.HeartbeatException(code, safeMessage);
    }

    private static ExecutionStartException startFailure(ErrorCode code, String safeMessage) {
        return new ExecutionStartException(code, safeMessage);
    }

    private LeaseRegistrationResult verifyIdempotentRequest(
            LeaseRequest existing,
            RegisterLeaseRequestCmd cmd,
            String tokenHash
    ) {
        boolean sameRequest =
                existing.evaluationTaskId().equals(cmd.evaluationTaskId())
                        && existing.workerNodeId().equals(cmd.workerNodeId())
                        && existing.workerInstanceId().equals(cmd.workerInstanceId())
                        && existing.leaseTokenHash().equals(tokenHash);
        if (!sameRequest) {
            throw new IdempotencyConflictException(
                    "lease_request_id 已用于不同的租约请求"
            );
        }

        return new LeaseRegistrationResult(
                existing,
                false
        );

    }

    private String sha256(String message) {
        try {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            byte[] bytes=digest.digest(message.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(
                    "当前环境不支持 SHA-256", e
            );
        }
    }


}

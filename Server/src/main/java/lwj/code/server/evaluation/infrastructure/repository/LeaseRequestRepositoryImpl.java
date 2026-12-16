package lwj.code.server.evaluation.infrastructure.repository;

import lombok.RequiredArgsConstructor;
import lwj.code.server.evaluation.application.LeaseRequestRepository;
import lwj.code.server.evaluation.domain.LeaseRequest;
import lwj.code.server.evaluation.infrastructure.entity.LeaseRequestEntity;
import lwj.code.server.evaluation.infrastructure.mapper.LeaseRequestMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class LeaseRequestRepositoryImpl implements LeaseRequestRepository {

    private final LeaseRequestMapper leaseMapper;


    @Override
    public Optional<LeaseRequest> findByLeaseRequestId(UUID leaseRequestId) {
        if (leaseRequestId == null) {
            throw new IllegalArgumentException(
                    "leaseRequestId 不能为空"
            );
        }

        LeaseRequestEntity entity =leaseMapper.selectById(leaseRequestId.toString());

        if (entity==null){
            return Optional.empty();
        }

        return Optional.of(toDomain(entity));
    }


    @Override
    public LeaseRequest save(LeaseRequest leaseRequest) {
        if (leaseRequest == null) {
            throw new IllegalArgumentException("leaseRequest 不能为空");
        }

        int rows = leaseMapper.insert(
                toEntity(leaseRequest)
        );

        if (rows != 1) {
            throw new IllegalStateException("保存租约请求失败");
        }

        return leaseRequest;
    }

    @Override
    public LeaseRequest findByIdForUpdate(UUID leaseRequestId) {
        if (leaseRequestId == null) {
            throw new IllegalArgumentException(
                    "leaseRequestId 不能为空"
            );
        }

        LeaseRequestEntity entity =leaseMapper.selectByRequestIdForUpdate(leaseRequestId.toString());

        if (entity==null){
            throw new IllegalArgumentException("不存在相关租约任务");
        }

        return toDomain(entity);
    }

    @Override
    public Optional<LeaseRequest> findOptionalByIdForUpdate(UUID leaseRequestId) {
        if (leaseRequestId == null) {
            throw new IllegalArgumentException("leaseRequestId 不能为空");
        }
        LeaseRequestEntity entity = leaseMapper.selectByRequestIdForUpdate(leaseRequestId.toString());
        return entity == null ? Optional.empty() : Optional.of(toDomain(entity));
    }

    @Override
    public void markExpired(UUID leaseRequestId, java.time.Instant now) {
        if (leaseRequestId == null || now == null) {
            throw new IllegalArgumentException("租约请求 ID 和时间不能为空");
        }

        int rows = leaseMapper.markExpired(
                leaseRequestId.toString(),
                LocalDateTime.ofInstant(now, ZoneOffset.UTC)
        );
        if (rows != 1) {
            throw new IllegalStateException("租约请求未能标记为过期");
        }
    }

    @Override
    public LeaseRequest markGranted(
            UUID leaseRequestId,
            UUID executionAttemptId,
            java.time.Instant now
    ) {
        if (leaseRequestId == null || executionAttemptId == null || now == null) {
            throw new IllegalArgumentException("授予租约参数不能为空");
        }

        int rows = leaseMapper.markGranted(
                leaseRequestId.toString(),
                executionAttemptId.toString(),
                LocalDateTime.ofInstant(now, ZoneOffset.UTC)
        );
        if (rows != 1) {
            throw new IllegalStateException("租约请求未能标记为已授予");
        }

        return findByLeaseRequestId(leaseRequestId)
                .orElseThrow(() -> new IllegalStateException(
                        "租约请求更新后无法读取"
                ));
    }

    @Override
    public LeaseRequest markAbandoned(UUID leaseRequestId, java.time.Instant now) {
        if (leaseRequestId == null || now == null) {
            throw new IllegalArgumentException("租约请求 ID 和时间不能为空");
        }

        int rows = leaseMapper.markAbandoned(
                leaseRequestId.toString(),
                LocalDateTime.ofInstant(now, ZoneOffset.UTC)
        );
        if (rows != 1) {
            throw new IllegalStateException("租约请求未能标记为已放弃");
        }

        return findByLeaseRequestId(leaseRequestId)
                .orElseThrow(() -> new IllegalStateException(
                        "租约请求更新后无法读取"
                ));
    }

    @Override
    public int reclaimExpired(java.time.Instant now, int batchSize) {
        if (now == null || batchSize < 1) {
            throw new IllegalArgumentException("回收时间和批量大小必须有效");
        }

        return leaseMapper.reclaimExpired(
                LocalDateTime.ofInstant(now, ZoneOffset.UTC),
                batchSize
        );
    }

    private LeaseRequestEntity toEntity(
            LeaseRequest leaseRequest
    ) {
        return LeaseRequestEntity.builder()
                .leaseRequestId(
                        leaseRequest.leaseRequestId().toString()
                )
                .evaluationTaskId(
                        leaseRequest.evaluationTaskId().toString()
                )
                .workerNodeId(leaseRequest.workerNodeId())
                .workerInstanceId(leaseRequest.workerInstanceId())
                .leaseTokenHash(
                        HexFormat.of().parseHex(
                                leaseRequest.leaseTokenHash()
                        )
                )
                .status(leaseRequest.status().name())
                .executionAttemptId(
                        leaseRequest.executionAttemptId() == null
                                ? null
                                : leaseRequest.executionAttemptId().toString()
                )
                .createdAt(
                        LocalDateTime.ofInstant(
                                leaseRequest.createdAt(),
                                ZoneOffset.UTC
                        )
                )
                .updatedAt(
                        LocalDateTime.ofInstant(
                                leaseRequest.updatedAt(),
                                ZoneOffset.UTC
                        )
                )
                .expiresAt(
                        LocalDateTime.ofInstant(
                                leaseRequest.expiresAt(),
                                ZoneOffset.UTC
                        )
                )
                .build();
    }

    private LeaseRequest toDomain(LeaseRequestEntity entity) {
        return new LeaseRequest(
                UUID.fromString(entity.getLeaseRequestId()),
                UUID.fromString(entity.getEvaluationTaskId()),
                entity.getWorkerNodeId(),
                entity.getWorkerInstanceId(),
                HexFormat.of().formatHex(entity.getLeaseTokenHash()),
                LeaseRequest.Status.valueOf(entity.getStatus()),
                entity.getExecutionAttemptId() == null
                        ? null
                        : UUID.fromString(entity.getExecutionAttemptId()),
                entity.getCreatedAt()
                        .toInstant(ZoneOffset.UTC),
                entity.getUpdatedAt()
                        .toInstant(ZoneOffset.UTC),
                entity.getExpiresAt()
                        .toInstant(ZoneOffset.UTC)
        );
    }
}

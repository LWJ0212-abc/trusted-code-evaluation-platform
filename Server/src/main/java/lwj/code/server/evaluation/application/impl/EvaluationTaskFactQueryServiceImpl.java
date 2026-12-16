package lwj.code.server.evaluation.application.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lwj.code.server.evaluation.api.dto.EvaluationTaskWorkerFactResponse;
import lwj.code.server.evaluation.application.EvaluationTaskFactQueryService;
import lwj.code.server.evaluation.application.EvaluationTaskRepository;
import lwj.code.server.evaluation.application.model.EvaluationTaskWorkerFact;
import lwj.code.server.submission.application.SubmissionRepository;
import lwj.code.server.submission.domain.EvaluationTaskStatus;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class EvaluationTaskFactQueryServiceImpl implements EvaluationTaskFactQueryService {

    private final EvaluationTaskRepository evaluationTaskRepository;
    private final SubmissionRepository submissionRepository;

    @Override
    public EvaluationTaskWorkerFactResponse getWorkerFact(UUID evaluationTaskId) {
            if (evaluationTaskId == null) {
                throw new IllegalArgumentException("evaluationTaskId 不能为空");
            }
            EvaluationTaskWorkerFact fact = evaluationTaskRepository.getWorkerFact(evaluationTaskId);
            var submission = submissionRepository.findById(fact.submissionId())
                    .orElseThrow(() -> new IllegalStateException("评测任务关联的提交事实不存在"));
            if (!Objects.equals(fact.contentVersion(), submission.contentVersion())) {
                throw new IllegalStateException("评测任务与提交的内容版本不一致");
            }

            return EvaluationTaskWorkerFactResponse.builder()
                    .evaluationTaskId(fact.evaluationTaskId())
                    .submissionId(fact.submissionId())
                    .language(submission.language())
                    .sourceSha256(submission.sourceSha256())
                    .sourceSizeBytes(submission.sourceSizeBytes())
                    .contentVersion(fact.contentVersion())
                    .revision(String.valueOf(fact.revision()))
                    .status(fact.status().toString())
                    .workerReceivable(Objects.equals(fact.status(), EvaluationTaskStatus.PENDING))
                    .build();
        }
}

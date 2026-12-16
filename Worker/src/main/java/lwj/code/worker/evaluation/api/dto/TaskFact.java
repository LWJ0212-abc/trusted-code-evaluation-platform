package lwj.code.worker.evaluation.api.dto;

import lombok.Builder;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;


@Builder
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TaskFact(
        String evaluationTaskId,
        String submissionId,
        String language,
        String sourceSha256,
        long sourceSizeBytes,
        String contentVersion,
        String revision,
        String status,
        boolean workerReceivable
) {
    /** 兼容只覆盖任务语言契约的旧单元测试构造方式。 */
    public TaskFact(String evaluationTaskId, String submissionId, String language,
                    String contentVersion, String revision, String status, boolean workerReceivable) {
        this(evaluationTaskId, submissionId, language, "0".repeat(64), 0L,
                contentVersion, revision, status, workerReceivable);
    }
}

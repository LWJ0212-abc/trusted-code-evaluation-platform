package lwj.code.server.evaluation.api.dto;

import lombok.Builder;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 评估任务的工作者事实（Worker Fact）响应。
 *
 * <p>JSON 序列化与反序列化时将自动映射为蛇形命名（{@code snake_case}）。
 *
 * @param evaluationTaskId 评估任务 ID（对应 JSON 字段：{@code evaluation_task_id}）
 * @param submissionId     提交记录 ID（对应 JSON 字段：{@code submission_id}）
 * @param contentVersion   内容版本（对应 JSON 字段：{@code content_version}）
 * @param revision         修订版本号（对应 JSON 字段：{@code revision}）
 * @param status           任务状态（对应 JSON 字段：{@code status}）
 * @param workerReceivable 是否可由工作者接收（对应 JSON 字段：{@code worker_receivable}）
 */
@Builder
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationTaskWorkerFactResponse(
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
}

package lwj.code.server.evaluation.api;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lwj.code.server.api.ApiResponse;
import lwj.code.server.api.RequestTraceId;
import lwj.code.server.evaluation.api.dto.EvaluationTaskWorkerFactResponse;
import lwj.code.server.evaluation.application.EvaluationTaskFactQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/evaluation-tasks")
@Slf4j
@RequiredArgsConstructor
public class EvaluationTaskFactController {

    private final EvaluationTaskFactQueryService queryService;
    private final RequestTraceId requestTraceId;
    private final Clock clock;

    @GetMapping("/{evaluationTaskId}/worker-fact")
    public ApiResponse<EvaluationTaskWorkerFactResponse> getWorkerFact(
            @PathVariable UUID evaluationTaskId,
            HttpServletRequest request
    ){
        log.info("查询事实并返回:{}",evaluationTaskId);
        if (evaluationTaskId==null){
            throw new IllegalArgumentException("evaluationTaskId 不能为空");
        }
        String traceId=requestTraceId.getOrCreate(request);
        EvaluationTaskWorkerFactResponse response=queryService.getWorkerFact(evaluationTaskId);
        return ApiResponse.success(response,traceId,clock);
    }
}

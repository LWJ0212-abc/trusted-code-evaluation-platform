package lwj.code.worker.evaluation.api;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lwj.code.worker.evaluation.api.dto.TaskFact;
import lwj.code.worker.evaluation.application.exception.PermanentMessageException;
import lwj.code.worker.evaluation.application.exception.RetryableServerException;
import lwj.code.worker.evaluation.application.exception.ServerAuthenticationException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.UUID;

@Component
@RequiredArgsConstructor // 为所有 final 字段自动生成构造器，配合 Spring 实现构造器注入
@Slf4j // 自动注入日志对象 log，方便后续补充请求/异常日志
public class ServerTaskFactClient {

    /**
     * Spring 声明式/流式 HTTP 客户端，用于发送内部接口请求
     */
    private final RestClient restClient;

    /**
     * Jackson 对象映射器，用于将响应 JSON 节点反序列化为业务领域对象
     */
    private final ObjectMapper objectMapper;

    /**
     * 根据评测任务 ID 查询任务事实信息
     *
     * @param evaluationTaskId 评测任务唯一标识，不能为空
     * @return 反序列化后的 {@link TaskFact} 对象
     * @throws IllegalArgumentException 当 {@code evaluationTaskId} 为 {@code null} 时抛出
     * @throws IllegalStateException    当响应体为空或 {@code data} 字段缺失/为 {@code null} 时抛出
     */
    public TaskFact fetchTaskFact(UUID evaluationTaskId) {
        try {
            // 1. 校验入参，防止空指针并尽早失败
            if (evaluationTaskId == null) {
                throw new IllegalArgumentException("evaluationTaskId 不能为空");
            }

            // 2. 获取认证信息（预留扩展点：如从上下文/配置读取 Token 并通过 .headers(...) 附加到请求头）

            // 3. 发起 GET 请求拉取内部 worker-fact 接口数据，并将响应解析为 JsonNode
            JsonNode body = restClient.get()
                    .uri("/internal/v1/evaluation-tasks/{evaluationTaskId}/worker-fact", evaluationTaskId)
                    .accept(MediaType.APPLICATION_JSON) // 声明期望接收 JSON 格式响应
                    .retrieve() // 真正触发 HTTP 请求并获取响应状态/响应体处理入口
                    .body(JsonNode.class); // 将响应体读取为 Jackson 的 JsonNode 树结构

            // 4. 校验响应结构：确保顶层 body 存在，且包装字段 data 既非缺失节点（MissingNode）也非 JSON null
            JsonNode data = body == null ? null : body.get("data");
            if (data == null || data.isNull()) {
                throw new IllegalStateException("Server 未返回任务事实");
            }
            // 5. 将 data 节点转换为目标 TaskFact 实体类并返回
            return objectMapper.convertValue(data, TaskFact.class);
        } catch (HttpClientErrorException.NotFound e) {
            throw new PermanentMessageException("Server 中不存在该评测任务", e);
        } catch (HttpClientErrorException.Unauthorized e) {
            throw new ServerAuthenticationException("Worker 身份认证失败", e);
        } catch (HttpClientErrorException.Forbidden e) {
            throw new ServerAuthenticationException("Worker 无权读取任务事实", e);
        } catch (HttpServerErrorException | ResourceAccessException e) {
            throw new RetryableServerException("暂时无法读取 Server 任务事实", e);
        }


    }
}

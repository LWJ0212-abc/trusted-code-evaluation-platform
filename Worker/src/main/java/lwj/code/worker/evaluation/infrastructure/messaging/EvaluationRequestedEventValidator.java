package lwj.code.worker.evaluation.infrastructure.messaging;

import com.networknt.schema.*;
import lwj.code.worker.evaluation.domain.ValidationResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

@Component
public class EvaluationRequestedEventValidator {

    private static final Pattern REVISION_PATTERN = Pattern.compile("^(0|[1-9][0-9]*)$");

    private final ObjectMapper objectMapper;
    private final JsonSchema jsonSchema;

    public EvaluationRequestedEventValidator(ObjectMapper objectMapper){
        this.objectMapper=objectMapper;
        //初始化jsonSchema
        try(InputStream in=getClass().getResourceAsStream(
                "/schemas/events/events-v1.schema.json")){

            if (in == null) {
                throw new IllegalStateException("找不到事件 JSON Schema");
            }

            this.jsonSchema= JsonSchemaFactory
                    .getInstance(SpecVersion.VersionFlag.V202012)
                    .getSchema(in);
        } catch (IOException e) {
            throw new IllegalStateException("读取事件 JSON Schema 失败", e);
        }
    }

    public ValidationResult validate(String rawJson){
        if (rawJson==null||rawJson.isBlank()){
            throw new IllegalArgumentException("消息内容不能为空");
        }
        //*1.检验格式
        Set<ValidationMessage> errors=jsonSchema.validate(rawJson, InputFormat.JSON);
        if (!errors.isEmpty()){
            String details=errors.stream()
                    .map(ValidationMessage::toString)
                    .collect(Collectors.joining(","));
            throw new IllegalArgumentException("事件不符合 JSON Schema: " + details);
        }
        //*2.解析json，yoghurt补充schema的业务约束
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            // 共享 Schema 也接受其他事件类型；此 Worker Listener 只处理这个类型。
            if (!"evaluation.requested".equals(root.path("event_type").asText())) {
                throw new IllegalArgumentException("不支持的事件类型");
            }

            validateUuid(root, "event_id");
            validateUuid(root, "aggregate_id");
            JsonNode payload = root.path("payload");
            validateUuid(payload, "submission_id");
            validateUuid(payload, "evaluation_task_id");
            validateUuid(payload, "content_version");
            JsonNode batchId = payload.get("batch_id");
            if (batchId != null && !batchId.isNull()) {
                validateUuid(payload, "batch_id");
            }

            String revision = root.path("aggregate_revision").asString();
            if (!REVISION_PATTERN.matcher(revision).matches()) {
                throw new IllegalArgumentException(
                        "aggregate_revision 必须是非负十进制数字字符串");
            }

            //*3. 检查额外约束。
            // Schema 的 date-time 允许时区偏移；项目契约要求 UTC Z。
            if (!root.path("occurred_at").asText().endsWith("Z")) {
                throw new IllegalArgumentException("occurred_at 必须使用 UTC Z 格式");
            }


            Instant time = Instant.parse(root.path("occurred_at").asString());


            String aggregateId = root.path("aggregate_id").asString();
            String taskId = root.path("payload")
                    .path("evaluation_task_id")
                    .asText();

            if (!aggregateId.equals(taskId)) {
                throw new IllegalArgumentException(
                        "aggregate_id 必须等于 payload.evaluation_task_id");
            }

            //*4. 解析 DTO，并计算 payload SHA-256。
            EvaluationRequestedEvent event =
                    objectMapper.readValue(rawJson, EvaluationRequestedEvent.class);

            String payloadSha256 = calculatePayloadSha256(root.path("payload"));

            return new ValidationResult(event, payloadSha256);
        }catch (DateTimeParseException e){
            throw new IllegalArgumentException("occurred_at 不是有效的 UTC 时间", e);
        }
        catch (IllegalArgumentException e){
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("无法解析评测事件", e);
        }
    }

    private void validateUuid(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString()) {
            throw new IllegalArgumentException(field + " 必须是 UUID 字符串");
        }
        String uuidText = value.asString();
        try {
            if (!UUID.fromString(uuidText).toString().equalsIgnoreCase(uuidText)) {
                throw new IllegalArgumentException(field + " 必须使用标准 UUID 格式");
            }
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(field + " 必须是有效 UUID", exception);
        }
    }

    private String calculatePayloadSha256(JsonNode payload)  {
        if (payload == null || !payload.isObject()) {
            throw new IllegalArgumentException("payload 必须是 JSON 对象");
        }
        try{
            JsonNode canonicalPayload = canonicalize(payload);
            byte[] canonicalJson = objectMapper.writeValueAsBytes(canonicalPayload);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonicalJson);
            return HexFormat.of().formatHex(hash);
        }catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前运行环境不支持 SHA-256", e);
        }

    }

    private JsonNode canonicalize(JsonNode node) {
        if (node.isObject()){
            ObjectNode result = objectMapper.createObjectNode();
            List<String> fields = new ArrayList<>(node.propertyNames());
            fields.sort(String::compareTo);
            for (String field:fields){
                result.set(field,canonicalize(node.get(field)));
            }
            return result;
        }
        if (node.isArray()){
            ArrayNode result = objectMapper.createArrayNode();
            for (JsonNode jsonNode:node){
                result.add(canonicalize(jsonNode));
            }
            return result;
        }
        return node;
    }
}

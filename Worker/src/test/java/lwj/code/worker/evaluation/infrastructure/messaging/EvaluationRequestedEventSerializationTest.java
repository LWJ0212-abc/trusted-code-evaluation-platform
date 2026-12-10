package lwj.code.worker.evaluation.infrastructure.messaging;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvaluationRequestedEventSerializationTest {

    /** 使用独立 Jackson 配置验证 Worker DTO 的实际 JSON 表示。 */
    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    /** 验证字段命名、revision 字符串和可空 batch_id 与共享契约样例一致。 */
    @Test
    void serializesToTheSharedEvaluationRequestedFixture() throws IOException {
        EvaluationRequestedEvent event = new EvaluationRequestedEvent(
                "10000000-0000-4000-8000-000000000001",
                EvaluationRequestedEvent.EVENT_TYPE,
                EvaluationRequestedEvent.SCHEMA_VERSION,
                "2026-11-17T02:00:00Z",
                "30000000-0000-4000-8000-000000000001",
                "0",
                "trace-01JCV6QZ5XW9F4M9V8P7",
                new EvaluationRequestedPayload(
                        "20000000-0000-4000-8000-000000000001",
                        "30000000-0000-4000-8000-000000000001",
                        "40000000-0000-4000-8000-000000000001",
                        null
                )
        );

        JsonNode actual = objectMapper.readTree(objectMapper.writeValueAsString(event));
        JsonNode fixture = objectMapper.readTree(Files.readString(fixturePath()));

        assertEquals(fixture, actual);
        assertTrue(actual.path("aggregate_revision").isTextual());
        assertTrue(actual.path("occurred_at").textValue().endsWith("Z"));
        assertTrue(actual.path("payload").has("batch_id"));
        assertTrue(actual.path("payload").get("batch_id").isNull());
    }

    /** 从 Server 文档目录或 Worker 本地副本定位共享事件样例。 */
    private static Path fixturePath() {
        Path serverFixture = Path.of("..", "Server", "docs", "fixtures", "events",
                "evaluation-requested.v1.json");
        if (Files.isRegularFile(serverFixture)) {
            return serverFixture;
        }
        return Path.of("docs", "fixtures", "events", "evaluation-requested.v1.json");
    }
}

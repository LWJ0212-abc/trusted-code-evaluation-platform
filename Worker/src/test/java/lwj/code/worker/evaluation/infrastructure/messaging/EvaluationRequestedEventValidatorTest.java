package lwj.code.worker.evaluation.infrastructure.messaging;

import org.junit.jupiter.api.Test;
import lwj.code.worker.evaluation.domain.ValidationResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EvaluationRequestedEventValidatorTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final EvaluationRequestedEventValidator validator =
            new EvaluationRequestedEventValidator(objectMapper);

    @Test
    void acceptsTheSharedEvaluationRequestedFixture() throws IOException {
        ValidationResult result =
                validator.validate(Files.readString(Path.of("src/test/resources/fixtures/events/evaluation-requested.v1.json")));

        assertEquals("evaluation.requested", result.event().eventType());
        assertEquals("0", result.event().aggregateRevision());
        assertEquals("40000000-0000-4000-8000-000000000001", result.event().payload().contentVersion());
        assertEquals(64, result.payloadSha256().length());
    }

    @Test
    void rejectsMissingRequiredPayloadFieldBeforeDeserialization() throws IOException {
        ObjectNode root = fixture();
        ((ObjectNode) root.get("payload")).remove("content_version");

        assertRejected(root);
    }

    @Test
    void rejectsUnknownEnvelopeProperty() throws IOException {
        ObjectNode root = fixture();
        root.put("unexpected", true);

        assertRejected(root);
    }

    @Test
    void rejectsUnknownPayloadProperty() throws IOException {
        ObjectNode root = fixture();
        ((ObjectNode) root.get("payload")).put("source_code", "must-not-be-in-event");

        assertRejected(root);
    }

    @Test
    void rejectsMalformedUuid() throws IOException {
        ObjectNode root = fixture();
        root.put("aggregate_id", "not-a-uuid");
        ((ObjectNode) root.get("payload")).put("evaluation_task_id", "not-a-uuid");

        assertRejected(root);
    }

    @Test
    void rejectsNegativeOrNonDecimalRevision() throws IOException {
        ObjectNode negative = fixture();
        negative.put("aggregate_revision", "-1");
        assertRejected(negative);

        ObjectNode decimal = fixture();
        decimal.put("aggregate_revision", "01");
        assertRejected(decimal);
    }

    @Test
    void requiresUtcZuluOccurredAt() throws IOException {
        ObjectNode root = fixture();
        root.put("occurred_at", "2026-11-17T10:00:00+08:00");

        assertRejected(root);
    }

    @Test
    void rejectsUnknownSchemaVersionAndMismatchedAggregateReference() throws IOException {
        ObjectNode version = fixture();
        version.put("schema_version", 2);
        assertRejected(version);

        ObjectNode aggregate = fixture();
        aggregate.put("aggregate_id", "50000000-0000-4000-8000-000000000001");
        assertRejected(aggregate);
    }

    @Test
    void acceptsUuidOrNullBatchIdAndRejectsOtherBatchValues() throws IOException {
        ObjectNode nullBatch = fixture();
        ((ObjectNode) nullBatch.get("payload")).putNull("batch_id");
        assertDoesNotThrow(() -> validator.validate(objectMapper.writeValueAsString(nullBatch)));

        ObjectNode uuidBatch = fixture();
        ((ObjectNode) uuidBatch.get("payload")).put("batch_id",
                "60000000-0000-4000-8000-000000000001");
        assertDoesNotThrow(() -> validator.validate(objectMapper.writeValueAsString(uuidBatch)));

        ObjectNode invalidBatch = fixture();
        ((ObjectNode) invalidBatch.get("payload")).put("batch_id", "batch-1");
        assertRejected(invalidBatch);
    }

    @Test
    void calculatesStablePayloadSha256AcrossFormattingAndPropertyOrder() throws IOException {
        ObjectNode first = fixture();
        ObjectNode second = fixture();
        ObjectNode payload = (ObjectNode) first.get("payload");
        ObjectNode reordered = objectMapper.createObjectNode();
        reordered.put("batch_id", payload.get("batch_id").isNull() ? (String) null : payload.get("batch_id").asText());
        reordered.put("content_version", payload.get("content_version").asText());
        reordered.put("evaluation_task_id", payload.get("evaluation_task_id").asText());
        reordered.put("submission_id", payload.get("submission_id").asText());
        second.set("payload", reordered);

        String firstHash = validator.validate(objectMapper.writeValueAsString(first)).payloadSha256();
        String secondHash = validator.validate(objectMapper.writeValueAsString(second)).payloadSha256();

        assertEquals(firstHash, secondHash);
    }

    private ObjectNode fixture() throws IOException {
        try (var fixture = getClass().getResourceAsStream("/fixtures/events/evaluation-requested.v1.json")) {
            if (fixture == null) throw new IOException("Worker event fixture is missing");
            return (ObjectNode) objectMapper.readTree(fixture);
        }
    }

    private void assertRejected(ObjectNode root) throws IOException {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> validator.validate(objectMapper.writeValueAsString(root)));
        assertEquals(false, exception.getMessage().isBlank());
    }

}

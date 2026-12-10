package lwj.code.worker.evaluation.api;

import lwj.code.worker.evaluation.application.exception.PermanentMessageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Live acceptance tests for the Worker client_credentials identity against Server. */
@SpringBootTest(properties = "spring.rabbitmq.listener.simple.auto-startup=false")
@EnabledIfEnvironmentVariable(named = "P0_2_REAL_AUTH_TEST", matches = "true")
class WorkerServiceAuthenticationIntegrationTest {

    @Value("${tcep.server.base-url}")
    private String serverBaseUrl;

    @Autowired
    private ServerTaskFactClient serverTaskFactClient;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Test
    void internalWorkerFactEndpointRejectsRequestsWithoutBearerToken() throws Exception {
        HttpResponse<Void> response = httpClient.send(
                HttpRequest.newBuilder(workerFactUri()).GET().build(),
                HttpResponse.BodyHandlers.discarding());

        assertEquals(401, response.statusCode());
    }

    @Test
    void configuredWorkerClientCredentialsAreAuthorizedByServer() {
        // A random task ID should reach the protected endpoint and return 404.
        // ServerTaskFactClient maps 401/403 to ServerAuthenticationException instead.
        assertThrows(PermanentMessageException.class,
                () -> serverTaskFactClient.fetchTaskFact(UUID.randomUUID()));
    }

    @Test
    void tokenWithoutWorkerReadPermissionIsForbiddenWhenProvided() throws Exception {
        String token = System.getenv("P0_2_NO_SCOPE_ACCESS_TOKEN");
        assumeTrue(
                token != null && !token.isBlank(),
                "Set P0_2_NO_SCOPE_ACCESS_TOKEN to a valid token without evaluation.task.read");

        HttpResponse<Void> response = httpClient.send(
                HttpRequest.newBuilder(workerFactUri())
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.discarding());

        assertEquals(403, response.statusCode());
    }

    @Test
    void workerTokenCanReadAnExistingEvaluationTaskWhenConfigured() {
        String taskId = System.getenv("P0_2_EVALUATION_TASK_ID");
        assumeTrue(taskId != null && !taskId.isBlank(),
                "Set P0_2_EVALUATION_TASK_ID to an existing evaluation task UUID");

        assertDoesNotThrow(() -> serverTaskFactClient.fetchTaskFact(UUID.fromString(taskId)));
    }

    @Test
    void expiredOrWrongIssuerTokenIsRejectedWhenProvided() throws Exception {
        String token = System.getenv("P0_2_INVALID_ACCESS_TOKEN");
        assumeTrue(token != null && !token.isBlank(),
                "Set P0_2_INVALID_ACCESS_TOKEN to an expired or wrong-issuer JWT");

        HttpResponse<Void> response = httpClient.send(
                HttpRequest.newBuilder(workerFactUri())
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.discarding());

        assertEquals(401, response.statusCode());
    }

    private URI workerFactUri() {
        return URI.create(serverBaseUrl
                + "/internal/v1/evaluation-tasks/"
                + UUID.randomUUID()
                + "/worker-fact");
    }

}

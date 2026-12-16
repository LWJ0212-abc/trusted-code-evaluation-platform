package lwj.code.worker.bootstrap.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(properties = {
        "WORKER_OAUTH2_CLIENT_ID=worker-service",
        "WORKER_OAUTH2_CLIENT_SECRET=test-secret",
        "WORKER_DB_USERNAME=worker-test",
        "WORKER_DB_PASSWORD=worker-test",
        "RABBITMQ_USERNAME=worker-test",
        "RABBITMQ_PASSWORD=worker-test",
        "spring.rabbitmq.listener.simple.auto-startup=false"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SecurityConfigurationTest {

    private static final AtomicInteger tokenRequestCount = new AtomicInteger();
    private static final AtomicInteger serverRequestCount = new AtomicInteger();
    private static final List<String> tokenRequestBodies = new CopyOnWriteArrayList<>();
    private static final List<String> authorizationHeaders = new CopyOnWriteArrayList<>();
    private static HttpServer keycloakServer;
    private static HttpServer applicationServer;

    /** OAuth2 Client Credentials 授权客户端管理器。 */
    @Autowired
    private OAuth2AuthorizedClientManager authorizedClientManager;

    /** 带服务身份认证拦截器的 Server HTTP 客户端。 */
    @Autowired
    private RestClient serverRestClient;

    @BeforeEach
    void resetObservations() {
        tokenRequestCount.set(0);
        serverRequestCount.set(0);
        tokenRequestBodies.clear();
        authorizationHeaders.clear();
    }

    @DynamicPropertySource
    static void registerLocalEndpoints(DynamicPropertyRegistry registry) {
        startMockServers();
        registry.add("spring.security.oauth2.client.provider.keycloak.token-uri",
                () -> "http://127.0.0.1:" + keycloakServer.getAddress().getPort() + "/token");
        registry.add("tcep.server.base-url",
                () -> "http://127.0.0.1:" + applicationServer.getAddress().getPort());
    }

    /** 确认注入的 RestClient 向 Keycloak 申请令牌并向 Server 附加 Bearer token。 */
    @Test
    void requestsClientCredentialsTokenAndSendsItToServer() {
        assertNotNull(authorizedClientManager);
        assertNotNull(serverRestClient);

        callServer();

        assertEquals(1, tokenRequestCount.get());
        assertEquals(1, serverRequestCount.get());
        assertTokenRequest(tokenRequestBodies.get(0));
        assertEquals(List.of("Bearer test-access-token-1"), authorizationHeaders);
    }

    /** 有效期内复用 token，超过 expiry 减去默认 clock skew 后重新申请。 */
    @Test
    void reusesTokenUntilItExpiresThenRequestsANewToken() throws InterruptedException {
        callServer();
        callServer();

        assertEquals(1, tokenRequestCount.get());
        assertEquals(List.of(
                "Bearer test-access-token-1",
                "Bearer test-access-token-1"
        ), authorizationHeaders);

        Thread.sleep(6_000);
        callServer();

        assertEquals(2, tokenRequestCount.get());
        assertEquals("Bearer test-access-token-2", authorizationHeaders.get(2));
        assertTokenRequest(tokenRequestBodies.get(1));
    }

    @AfterAll
    static void stopMockServers() {
        if (keycloakServer != null) {
            keycloakServer.stop(0);
        }
        if (applicationServer != null) {
            applicationServer.stop(0);
        }
    }

    private static void startMockServers() {
        if (keycloakServer != null) {
            return;
        }
        try {
            keycloakServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            keycloakServer.createContext("/token", SecurityConfigurationTest::handleTokenRequest);
            keycloakServer.start();

            applicationServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            applicationServer.createContext("/internal/test", exchange -> {
                authorizationHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
                serverRequestCount.incrementAndGet();
                respond(exchange, 200, "ok");
            });
            applicationServer.start();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start local OAuth2 test servers", exception);
        }
    }

    private static void handleTokenRequest(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        tokenRequestBodies.add(body);
        int requestNumber = tokenRequestCount.incrementAndGet();
        respond(exchange, 200, """
                {"access_token":"test-access-token-%d","token_type":"Bearer","expires_in":65,"scope":"evaluation.task.read evaluation.task.control"}
                """.formatted(requestNumber));
    }

    private void callServer() {
        String response = serverRestClient.get()
                .uri("/internal/test")
                .retrieve()
                .body(String.class);
        assertEquals("ok", response);
    }

    private static void assertTokenRequest(String body) {
        Map<String, String> parameters = java.util.Arrays.stream(body.split("&"))
                .map(part -> part.split("=", 2))
                .collect(Collectors.toMap(
                        pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                        pair -> URLDecoder.decode(pair.length > 1 ? pair[1] : "", StandardCharsets.UTF_8)
                ));
        assertEquals("client_credentials", parameters.get("grant_type"));
        assertTrue(parameters.get("scope").contains("evaluation.task.read"));
        assertTrue(parameters.get("scope").contains("evaluation.task.control"));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var responseBody = exchange.getResponseBody()) {
            responseBody.write(bytes);
        }
    }
}

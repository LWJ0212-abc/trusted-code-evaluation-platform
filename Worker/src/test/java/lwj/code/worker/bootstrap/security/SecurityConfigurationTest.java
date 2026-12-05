package lwj.code.worker.bootstrap.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(properties = {
        "WORKER_OAUTH2_CLIENT_ID=worker-service",
        "WORKER_OAUTH2_CLIENT_SECRET=test-secret",
        "KEYCLOAK_TOKEN_URI=http://127.0.0.1:8765/realms/tcep-m0/protocol/openid-connect/token",
        "TCEP_SERVER_BASE_URL=http://127.0.0.1:8081"
})
class SecurityConfigurationTest {

    @Autowired
    private OAuth2AuthorizedClientManager authorizedClientManager;

    @Autowired
    private RestClient serverRestClient;

    @Test
    void exposesServiceTokenManagerAndServerRestClient() {
        assertNotNull(authorizedClientManager);
        assertNotNull(serverRestClient);
    }
}

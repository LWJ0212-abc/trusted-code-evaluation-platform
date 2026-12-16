package lwj.code.worker.bootstrap.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.*;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import java.net.http.HttpClient;
import java.time.Duration;


@Configuration
public class SecurityConfiguration {

    private static final String WORKER_SERVICE_ID = "worker-service";


    /**
     * OAuth2AuthorizedClientManager 负责对 OAuth2AuthorizedClient（们）进行整体管理。
     *
     * 主要职责包括：
     * 通过使用 OAuth2AuthorizedClientProvider 来授权（或重新授权）一个 OAuth 2.0 客户端。
     * 委托持久化 OAuth2AuthorizedClient，通常通过使用 OAuth2AuthorizedClientService 或 OAuth2AuthorizedClientRepository 来实现。
     * 当 OAuth 2.0 客户端成功完成授权（或重新授权）时，委托给 OAuth2AuthorizationSuccessHandler。
     * 当 OAuth 2.0 客户端授权（或重新授权）失败时，委托给 OAuth2AuthorizationFailureHandler 进行处理。
     * @return
     */
    // 注册为 Spring 容器中的 OAuth2AuthorizedClientManager Bean，供后台 Worker 的 RestClient / WebClient 或 HTTP 接口客户端接入使用
    @Bean
    public OAuth2AuthorizedClientManager oAuth2AuthorizedClientManager(
            // 客户端注册信息仓库：存放 client-id、client-secret、grant-type（如 client_credentials）及 Keycloak 等认证服务器地址
            ClientRegistrationRepository clientRegistrationRepository,
            // 已授权客户端服务：不依赖 Servlet Web 请求上下文，适合后台线程/Worker 存取与复用已授权客户端（通常含 Access Token）
            OAuth2AuthorizedClientService oAuth2AuthorizedClientService
    ) {
        // 构建授权策略提供器：仅启用客户端凭证模式（client_credentials），适用于无用户参与的后台 Worker 服务间调用
        OAuth2AuthorizedClientProvider oAuth2AuthorizedClientProvider = OAuth2AuthorizedClientProviderBuilder
                .builder()
                .clientCredentials()
                .build();

        // 创建 AuthorizedClientServiceOAuth2AuthorizedClientManager，适配无 HTTP 请求上下文的后台线程（如 RabbitMQ 消费者、定时任务）
        AuthorizedClientServiceOAuth2AuthorizedClientManager authorizedClientManager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                        clientRegistrationRepository,
                        oAuth2AuthorizedClientService
                );

        // 绑定授权策略：在无可用 Token 或 Token 过期/即将过期时，按 client_credentials 重新申请 Token（通常不走 refresh token）
        authorizedClientManager.setAuthorizedClientProvider(oAuth2AuthorizedClientProvider);

        // 返回管理器实例；注意它本身不自动改写 HTTP 请求，需接入 RestClient / WebClient 并指定对应 registration（如 worker-service）才会自动携带 Bearer Token
        return authorizedClientManager;
    }



    // 将该方法注册为 Spring 容器中的 RestClient Bean，供后台 Worker（如 RabbitMQ 消费者、定时任务）发起带认证的 HTTP 请求
    @Bean
    public RestClient restClient(
            // OAuth2 授权客户端管理器：负责按需向 Keycloak 申请、缓存并在快过期时重新获取 Access Token
            OAuth2AuthorizedClientManager oAuth2AuthorizedClientManager,
            // 从配置文件读取目标下游服务的根地址（例如 http://tcep-server:8080），相对路径会自动拼接在其后
            @Value("${tcep.server.base-url}") String serverBaseUrl,
            @Value("${tcep.server.connect-timeout:PT5S}") Duration connectTimeout,
            @Value("${tcep.server.read-timeout:PT30S}") Duration readTimeout
    ) {
        // 创建 OAuth2 请求拦截器：在 HTTP 请求发出前自动获取/复用 Token，并加上 Authorization: Bearer <token> 请求头
        OAuth2ClientHttpRequestInterceptor interceptor =
                new OAuth2ClientHttpRequestInterceptor(oAuth2AuthorizedClientManager);

        // 固定指定客户端注册 ID（如 "worker-service"）：所有经过该拦截器的请求都使用同一套 client-id/secret 与授权配置换取 Token
        interceptor.setClientRegistrationIdResolver(
                request -> WORKER_SERVICE_ID
        );

        // 固定指定服务身份主体（Principal）：后台线程无当前登录用户，用固定的匿名服务身份保证 Token 缓存键稳定，从而复用已获取的 Token
        interceptor.setPrincipalResolver(
                request -> new AnonymousAuthenticationToken(
                        "worker-service", // 令牌标识 key，保持固定以维持身份对象稳定
                        "worker-service", // 主体名称 principal，与客户端注册 ID 共同用于存储和查找缓存的已授权客户端
                        AuthorityUtils.createAuthorityList("ROLE_WORKER") // 本地内存中的角色标记（满足构造要求，不会自动写入 Keycloak 的 JWT Token）
                )
        );

        // 构建 RestClient：挂载自动携带 Token 的拦截器并设置默认目标服务根地址，返回可供业务注入使用的客户端实例
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);

        return RestClient.builder()
                .requestInterceptor(interceptor)
                .requestFactory(requestFactory)
                .baseUrl(serverBaseUrl)
                .build();
    }

}

package lwj.code.server.outbox.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.mysql.cj.jdbc.MysqlDataSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import lwj.code.server.outbox.application.OutboxEventRepository;
import lwj.code.server.outbox.domain.OutboxAggregateType;
import lwj.code.server.outbox.domain.OutboxEvent;
import lwj.code.server.outbox.domain.OutboxEventStatus;
import lwj.code.server.outbox.domain.OutboxEventType;
import lwj.code.server.outbox.infrastructure.persistence.mapper.OutboxEventMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringJUnitConfig(OutboxEventRepositoryMySqlTest.TestConfiguration.class)
@Testcontainers(disabledWithoutDocker = true)
class OutboxEventRepositoryMySqlTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("outbox_test")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void mysqlProperties(DynamicPropertyRegistry registry) {
        registry.add("test.mysql.jdbc-url", MYSQL::getJdbcUrl);
        registry.add("test.mysql.username", MYSQL::getUsername);
        registry.add("test.mysql.password", MYSQL::getPassword);
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OutboxEventRepository repository;

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @BeforeEach
    void createOutboxTable() {
        jdbcTemplate.execute("DROP TABLE IF EXISTS outbox_event");
        jdbcTemplate.execute("""
                CREATE TABLE outbox_event (
                    event_id CHAR(36) NOT NULL,
                    event_type VARCHAR(128) NOT NULL,
                    schema_version SMALLINT UNSIGNED NOT NULL,
                    aggregate_type VARCHAR(64) NOT NULL,
                    aggregate_id CHAR(36) NOT NULL,
                    aggregate_revision BIGINT UNSIGNED NOT NULL,
                    trace_id VARCHAR(128) NOT NULL,
                    payload_json JSON NOT NULL,
                    occurred_at DATETIME(6) NOT NULL,
                    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                    attempts INT UNSIGNED NOT NULL DEFAULT 0,
                    next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                    claim_token CHAR(36) NULL,
                    claimed_until DATETIME(6) NULL,
                    last_error_code VARCHAR(128) NULL,
                    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                    published_at DATETIME(6) NULL,
                    PRIMARY KEY (event_id),
                    UNIQUE KEY uk_outbox_logical_event
                        (aggregate_type, aggregate_id, event_type, aggregate_revision),
                    KEY idx_outbox_pending (status, next_attempt_at),
                    KEY idx_outbox_expired_claim (status, claimed_until)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
    }

    @Test
    void savePersistsRelayLeaseRetryAndPublishFields() throws Exception {
        LocalDateTime occurredAt = LocalDateTime.of(2026, 11, 19, 8, 0, 0, 123456000);
        LocalDateTime nextAttemptAt = occurredAt.plusMinutes(2);
        LocalDateTime claimedUntil = occurredAt.plusMinutes(5);
        LocalDateTime publishedAt = occurredAt.plusSeconds(3);
        OutboxEvent event = OutboxEvent.builder()
                .eventId("018f0000-0000-7000-8000-000000000101")
                .eventType(OutboxEventType.EVALUATION_REQUESTED)
                .schemaVersion(1)
                .aggregateType(OutboxAggregateType.EVALUATION_TASK)
                .aggregateId("018f0000-0000-7000-8000-000000000102")
                .aggregateRevision(4L)
                .traceId("trace-outbox-mysql")
                .payloadJson("{\"submission_id\":\"submission-1\",\"batch_id\":null}")
                .occurredAt(occurredAt)
                .status(OutboxEventStatus.PUBLISHING)
                .attempts(3)
                .nextAttemptAt(nextAttemptAt)
                .claimToken("018f0000-0000-7000-8000-000000000103")
                .claimedUntil(claimedUntil)
                .lastErrorCode("BROKER_TIMEOUT")
                .createdAt(occurredAt)
                .publishedAt(publishedAt)
                .build();

        repository.save(event);

        OutboxRow row = jdbcTemplate.queryForObject(
                "SELECT event_id, event_type, schema_version, aggregate_type, aggregate_id, "
                        + "aggregate_revision, trace_id, payload_json, occurred_at, status, attempts, "
                        + "next_attempt_at, claim_token, claimed_until, last_error_code, created_at, published_at "
                        + "FROM outbox_event WHERE event_id = ?",
                (rs, rowNum) -> new OutboxRow(
                        rs.getString("event_id"), rs.getString("event_type"), rs.getInt("schema_version"),
                        rs.getString("aggregate_type"), rs.getString("aggregate_id"), rs.getLong("aggregate_revision"),
                        rs.getString("trace_id"), rs.getString("payload_json"), rs.getTimestamp("occurred_at").toLocalDateTime(),
                        rs.getString("status"), rs.getInt("attempts"), rs.getTimestamp("next_attempt_at").toLocalDateTime(),
                        rs.getString("claim_token"), rs.getTimestamp("claimed_until").toLocalDateTime(),
                        rs.getString("last_error_code"), rs.getTimestamp("created_at").toLocalDateTime(),
                        rs.getTimestamp("published_at").toLocalDateTime()
                ),
                event.eventId()
        );

        assertEquals(event.eventId(), row.eventId());
        assertEquals("evaluation.requested", row.eventType());
        assertEquals(1, row.schemaVersion());
        assertEquals("EVALUATION_TASK", row.aggregateType());
        assertEquals(event.aggregateId(), row.aggregateId());
        assertEquals(4L, row.aggregateRevision());
        assertEquals(event.traceId(), row.traceId());
        assertEquals(
                objectMapper.readTree(event.payloadJson()),
                objectMapper.readTree(row.payloadJson())
        );
        assertEquals(event.occurredAt(), row.occurredAt());
        assertEquals("PUBLISHING", row.status());
        assertEquals(3, row.attempts());
        assertEquals(event.nextAttemptAt(), row.nextAttemptAt());
        assertEquals(event.claimToken(), row.claimToken());
        assertEquals(event.claimedUntil(), row.claimedUntil());
        assertEquals(event.lastErrorCode(), row.lastErrorCode());
        assertEquals(event.createdAt(), row.createdAt());
        assertEquals(event.publishedAt(), row.publishedAt());
    }

    @Test
    void newPendingEventLeavesLeaseErrorAndPublishedFieldsNull() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 19, 8, 0);
        OutboxEvent event = OutboxEvent.builder()
                .eventId("018f0000-0000-7000-8000-000000000111")
                .eventType(OutboxEventType.EVALUATION_REQUESTED)
                .schemaVersion(1)
                .aggregateType(OutboxAggregateType.EVALUATION_TASK)
                .aggregateId("018f0000-0000-7000-8000-000000000112")
                .aggregateRevision(0L)
                .traceId("trace-pending")
                .payloadJson("{\"batch_id\":null}")
                .occurredAt(now)
                .status(OutboxEventStatus.PENDING)
                .attempts(0)
                .nextAttemptAt(now)
                .createdAt(now)
                .build();

        repository.save(event);

        Integer[] nullableCount = jdbcTemplate.queryForObject(
                "SELECT claim_token IS NULL, claimed_until IS NULL, last_error_code IS NULL, published_at IS NULL "
                        + "FROM outbox_event WHERE event_id = ?",
                (rs, rowNum) -> new Integer[]{rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)},
                event.eventId()
        );
        assertEquals(1, nullableCount[0]);
        assertEquals(1, nullableCount[1]);
        assertEquals(1, nullableCount[2]);
        assertEquals(1, nullableCount[3]);
        assertNull(jdbcTemplate.queryForObject(
                "SELECT published_at FROM outbox_event WHERE event_id = ?", Object.class, event.eventId()));
    }

    @Test
    void claimBatchClaimsDuePendingAndExpiredPublishingButSkipsNotYetEligibleEvents() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 23, 8, 0);
        OutboxEvent duePending = newEvent(now, now.minusSeconds(1), OutboxEventStatus.PENDING, null, null);
        OutboxEvent futurePending = newEvent(now, now.plusSeconds(1), OutboxEventStatus.PENDING, null, null);
        OutboxEvent expiredPublishing = newEvent(
                now, now, OutboxEventStatus.PUBLISHING, "old-expired-token", now.minusNanos(1));
        OutboxEvent activePublishing = newEvent(
                now, now, OutboxEventStatus.PUBLISHING, "active-token", now.plusSeconds(1));
        repository.save(duePending);
        repository.save(futurePending);
        repository.save(expiredPublishing);
        repository.save(activePublishing);

        String claimToken = UUID.randomUUID().toString();
        List<OutboxEvent> claimed = repository.claimBatch(now, claimToken, now.plusMinutes(1), 10);

        assertEquals(2, claimed.size());
        assertTrue(claimed.stream().anyMatch(event -> event.eventId().equals(duePending.eventId())));
        assertTrue(claimed.stream().anyMatch(event -> event.eventId().equals(expiredPublishing.eventId())));
        assertTrue(claimed.stream().allMatch(event -> event.status() == OutboxEventStatus.PUBLISHING));
        assertTrue(claimed.stream().allMatch(event -> event.attempts() == 1));
        assertTrue(claimed.stream().allMatch(event -> claimToken.equals(event.claimToken())));
        assertEquals(1, statusCount("PENDING", futurePending.eventId()));
        assertEquals("active-token", claimTokenFor(activePublishing.eventId()));
    }

    @Test
    void expiredLeaseCanBeReclaimedAndOldTokenCannotChangeItsState() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 23, 9, 0);
        OutboxEvent event = newEvent(
                now, now, OutboxEventStatus.PUBLISHING, "old-token", now.minusSeconds(1));
        repository.save(event);

        String newToken = UUID.randomUUID().toString();
        List<OutboxEvent> claimed = repository.claimBatch(now, newToken, now.plusMinutes(1), 1);

        assertEquals(1, claimed.size());
        assertFalse(repository.markPublished(event.eventId(), "old-token", now));
        assertFalse(repository.markRetry(event.eventId(), "old-token", now.plusMinutes(2), "OLD_RELAY"));
        assertFalse(repository.markDead(event.eventId(), "old-token", "OLD_RELAY"));
        assertEquals("PUBLISHING", statusFor(event.eventId()));
        assertEquals(newToken, claimTokenFor(event.eventId()));
        assertTrue(repository.markPublished(event.eventId(), newToken, now));
        assertEquals("PUBLISHED", statusFor(event.eventId()));
    }

    @Test
    void concurrentRelaysCannotClaimTheSameEventWithAnActiveLease() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 11, 23, 10, 0);
        repository.save(newEvent(now, now, OutboxEventStatus.PENDING, null, null));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<List<OutboxEvent>> first = executor.submit(() -> {
                start.await();
                return repository.claimBatch(now, UUID.randomUUID().toString(), now.plusMinutes(1), 1);
            });
            Future<List<OutboxEvent>> second = executor.submit(() -> {
                start.await();
                return repository.claimBatch(now, UUID.randomUUID().toString(), now.plusMinutes(1), 1);
            });

            start.countDown();
            assertEquals(1, first.get().size() + second.get().size());
        } finally {
            executor.shutdownNow();
        }
    }

    private OutboxEvent newEvent(
            LocalDateTime createdAt,
            LocalDateTime nextAttemptAt,
            OutboxEventStatus status,
            String claimToken,
            LocalDateTime claimedUntil) {
        String suffix = UUID.randomUUID().toString();
        return OutboxEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType(OutboxEventType.EVALUATION_REQUESTED)
                .schemaVersion(1)
                .aggregateType(OutboxAggregateType.EVALUATION_TASK)
                .aggregateId(UUID.randomUUID().toString())
                .aggregateRevision(0L)
                .traceId("trace-" + suffix)
                .payloadJson("{\"submission_id\":\"" + suffix + "\",\"batch_id\":null}")
                .occurredAt(createdAt)
                .status(status)
                .attempts(0)
                .nextAttemptAt(nextAttemptAt)
                .claimToken(claimToken)
                .claimedUntil(claimedUntil)
                .createdAt(createdAt)
                .build();
    }

    private int statusCount(String status, String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_id = ? AND status = ?",
                Integer.class, eventId, status);
    }

    private String statusFor(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM outbox_event WHERE event_id = ?", String.class, eventId);
    }

    private String claimTokenFor(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT claim_token FROM outbox_event WHERE event_id = ?", String.class, eventId);
    }

    private record OutboxRow(
            String eventId,
            String eventType,
            int schemaVersion,
            String aggregateType,
            String aggregateId,
            long aggregateRevision,
            String traceId,
            String payloadJson,
            LocalDateTime occurredAt,
            String status,
            int attempts,
            LocalDateTime nextAttemptAt,
            String claimToken,
            LocalDateTime claimedUntil,
            String lastErrorCode,
            LocalDateTime createdAt,
            LocalDateTime publishedAt
    ) {
    }

    @Configuration
    @org.mybatis.spring.annotation.MapperScan(
            basePackageClasses = OutboxEventMapper.class,
            sqlSessionFactoryRef = "sqlSessionFactory")
    static class TestConfiguration {

        @Bean
        DataSource dataSource(
                @Value("${test.mysql.jdbc-url}") String jdbcUrl,
                @Value("${test.mysql.username}") String username,
                @Value("${test.mysql.password}") String password) {
            MysqlDataSource dataSource = new MysqlDataSource();
            dataSource.setURL(jdbcUrl);
            dataSource.setUser(username);
            dataSource.setPassword(password);
            return dataSource;
        }

        @Bean
        org.apache.ibatis.session.SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            MybatisConfiguration configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            org.mybatis.spring.SqlSessionFactoryBean factory = new org.mybatis.spring.SqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            factory.setConfiguration(configuration);
            return factory.getObject();
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        OutboxEventRepository outboxEventRepository(OutboxEventMapper mapper) {
            return new OutboxEventRepositoryImpl(mapper);
        }
    }
}

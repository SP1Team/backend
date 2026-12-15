package cz.fit.cvut.seatlock;

import cz.fit.cvut.seatlock.es_documents.ActivitySearchRepository;
import cz.fit.cvut.seatlock.es_documents.PerformerSearchRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.sql.DriverManager;
import java.util.UUID;

/** Full application wiring on an expendable schema; never reads the local user's database or search index. */
@SpringBootTest(properties={"grpc.server.port=0","spring.elasticsearch.uris=http://127.0.0.1:19200",
        "security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","SEATLOCK_INTERNAL_TOKEN=isolated-context-test",
        "SOCKET_INTERNAL_URL=http://127.0.0.1:18099","spring.ai.openai.api-key=",
        "logging.level.org.jooq.tools.LoggerListener=OFF"})
@EnabledIfEnvironmentVariable(named="SEATLOCK_AUCTION_POSTGRES_TESTS",matches="true")
@DirtiesContext
@org.springframework.context.annotation.Import(SeatlockApplicationTests.IsolatedJooqConfiguration.class)
class SeatlockApplicationTests {
    private static final String URL="jdbc:postgresql://127.0.0.1:55439/auction_models_test";
    private static final String SCHEMA="application_context_"+UUID.randomUUID().toString().replace("-","");
    @MockitoBean ActivitySearchRepository activities;
    @MockitoBean PerformerSearchRepository performers;
    @DynamicPropertySource static void isolatedDatabase(DynamicPropertyRegistry registry) throws Exception {
        try(var connection=DriverManager.getConnection(URL,"auction_test","auction_test_only")) {
            connection.createStatement().execute("create schema "+SCHEMA);
        }
        registry.add("spring.datasource.url",()->URL+"?currentSchema="+SCHEMA);
        registry.add("spring.datasource.username",()->"auction_test");
        registry.add("spring.datasource.password",()->"auction_test_only");
    }
    @AfterAll static void cleanup(@org.springframework.beans.factory.annotation.Autowired org.springframework.context.ConfigurableApplicationContext context) throws Exception {
        context.getBean(org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor.class).destroy();
        var executor = context.getBean(org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class)
                .getScheduledThreadPoolExecutor();
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        executor.shutdown();
        if (!executor.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)) {
            throw new IllegalStateException("Test scheduler did not stop before schema cleanup");
        }
        try(var connection=DriverManager.getConnection(URL,"auction_test","auction_test_only")) {
            connection.createStatement().execute("drop schema if exists "+SCHEMA+" cascade");
        }
    }
    @org.springframework.boot.test.context.TestConfiguration
    static class IsolatedJooqConfiguration {
        @org.springframework.context.annotation.Bean
        org.jooq.conf.Settings isolatedJooqSettings() {
            return new org.jooq.conf.Settings().withRenderSchema(false);
        }
    }
    @Test void contextLoads(@org.springframework.beans.factory.annotation.Autowired org.jooq.DSLContext dsl) {
        org.assertj.core.api.Assertions.assertThat(dsl.fetchCount(cz.fit.cvut.seatlock.generated.Tables.APP_USER)).isZero();
    }
}

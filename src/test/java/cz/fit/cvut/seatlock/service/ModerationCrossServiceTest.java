package cz.fit.cvut.seatlock.service;

import com.sun.net.httpserver.HttpServer;
import cz.fit.cvut.seatlock.controller.AdminUserController;
import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.AccountBannedException;
import cz.fit.cvut.seatlock.repository.*;
import cz.fit.cvut.seatlock.security.*;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import liquibase.*;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.conf.Settings;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in test: real Java gRPC / Go HTTP+WS, disposable PostgreSQL schema and miniredis only. */
@EnabledIfEnvironmentVariable(named="SEATLOCK_CROSS_SERVICE_TEST",matches="true")
class ModerationCrossServiceTest {
    private static final String TEST_URL = "jdbc:postgresql://127.0.0.1:55439/auction_models_test";
    private static final String TEST_USER = "auction_test", TEST_PASSWORD = "auction_test_only";
    @Test void javaAndGoEnforceOneModerationLifecycle() throws Exception {
        final String internalToken="isolated-cross-service-test-token";
        final String jwtSecret="AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
        UUID target=UUID.randomUUID();UUID admin=UUID.randomUUID();
        String schema = "moderation_cross_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(TEST_URL, TEST_USER, TEST_PASSWORD)) {
            connection.createStatement().execute("create schema " + schema);
        }
        try(var context=new AnnotationConfigApplicationContext()){
            context.registerBean(DataSource.class, () -> new DriverManagerDataSource(
                    TEST_URL + "?currentSchema=" + schema, TEST_USER, TEST_PASSWORD));
            context.register(Config.class);
            context.refresh();
            try(var connection=context.getBean(DataSource.class).getConnection();var migration=new Liquibase(
                    "db/changelog/changelog-master.xml",new ClassLoaderResourceAccessor(),new JdbcConnection(connection))){
                migration.getDatabase().setDefaultSchemaName(schema);
                migration.update(new Contexts(),new LabelExpression());
            }
            var dsl=context.getBean(DSLContext.class);var repository=context.getBean(UserModerationRepository.class);
            dsl.insertInto(APP_USER).set(APP_USER.ID,target).set(APP_USER.EMAIL,"cross@example.invalid")
                    .set(APP_USER.PASSWORD,"unused-hash").set(APP_USER.NAME,"Cross").set(APP_USER.SURNAME,"Test")
                    .set(APP_USER.COUNTRY_CODE,"420").set(APP_USER.PHONE_NUMBER,"777123456").set(APP_USER.ROLE,"ROLE_CUSTOMER").execute();
            dsl.insertInto(APP_ORDER).set(APP_ORDER.ID,UUID.randomUUID()).set(APP_ORDER.USER_ID,target)
                    .set(APP_ORDER.STATUS,"PAID").set(APP_ORDER.CREATED_AT,java.time.LocalDateTime.now()).set(APP_ORDER.TOTAL_PRICE, new java.math.BigDecimal("10.0")).execute();
            var principal=new SeatlockUserDetails(target,"cross@example.invalid","unused",List.of(Role.ROLE_CUSTOMER));
            var actor=new SeatlockUserDetails(admin,"admin@example.invalid","unused",List.of(Role.ROLE_ADMIN));
            var jwt=new JWTUtils();ReflectionTestUtils.setField(jwt,"secretKey",jwtSecret);
            var authentication=new InternalGrpcAuthentication();ReflectionTestUtils.setField(authentication,"token",internalToken);
            Server grpc=NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1",0))
                    .addService(ServerInterceptors.intercept(new SeatGrpcService(new TicketRepository(dsl),repository),authentication)).build().start();
            HttpServer fixture=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            fixture.createContext("/",exchange->{
                int status=200;String body;
                try{
                    switch(exchange.getRequestURI().getPath()){
                        case "/token" -> body=jwt.generateShortLivedToken(principal);
                        case "/profile" -> body=new UserService(context.getBean(UserRepository.class),null,null).me(principal.getUsername()).status();
                        case "/orders" -> body=Integer.toString(new OrderRepository(dsl).findByUserId(target).size());
                        case "/checkout" -> {
                            try{new OrderService(null,context.getBean(UserRepository.class),null,null,null,null).checkout(target,UUID.randomUUID(),List.of(UUID.randomUUID()));body="unexpected";}
                            catch(AccountBannedException ex){status=403;body="ACCOUNT_BANNED";}
                        }
                        case "/ban", "/unban" -> {
                            String socketUrl=exchange.getRequestHeaders().getFirst("X-Test-Socket-URL");
                            if(socketUrl==null||!socketUrl.startsWith("http://127.0.0.1:"))throw new IllegalArgumentException("Expected isolated Go fixture");
                            var transport=new SocketRestrictionClient();ReflectionTestUtils.setField(transport,"baseUrl",socketUrl);ReflectionTestUtils.setField(transport,"token",internalToken);
                            var sync=new RestrictionSyncService(repository,transport);
                            var controller=new AdminUserController(null,context.getBean(UserModerationService.class),sync);
                            boolean banned=exchange.getRequestURI().getPath().equals("/ban");
                            var response=banned?controller.ban(actor,target,new BanUserRequest("Internal fixture reason",0L))
                                    :controller.unban(actor,target,new UnbanUserRequest(1L));
                            status=response.getStatusCode().value();body=response.getBody().status();
                        }
                        default -> {status=404;body="Unknown fixture route";}
                    }
                }catch(Exception ex){status=500;body=ex.getClass().getSimpleName();}
                byte[] bytes=body.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,bytes.length);
                try(var output=exchange.getResponseBody()){output.write(bytes);}
            });
            fixture.start();
            try{
                String socketProject=Objects.requireNonNull(System.getenv("SEATLOCK_SOCKET_PROJECT"),"Set SEATLOCK_SOCKET_PROJECT to the sibling repository");
                var builder=new ProcessBuilder("go","test","-race","./internal/handler","-run","^TestJavaTransportContract$","-count=1","-v").directory(Path.of(socketProject).toFile());
                var env=builder.environment();env.put("SEATLOCK_INTERNAL_TOKEN",internalToken);
                env.put("SEATLOCK_TEST_GRPC_ADDR","127.0.0.1:"+grpc.getPort());
                env.put("SEATLOCK_TEST_CONTROL_URL","http://127.0.0.1:"+fixture.getAddress().getPort());
                env.put("SEATLOCK_TEST_USER_ID",target.toString());env.put("SEATLOCK_TEST_JWT_SECRET",jwtSecret);
                env.putIfAbsent("GOCACHE",System.getProperty("java.io.tmpdir")+"/seatlock-ban-gocache");
                env.putIfAbsent("GOMODCACHE",System.getProperty("java.io.tmpdir")+"/seatlock-ban-gomodcache");env.put("GOPROXY","off");
                Path output=Files.createTempFile("seatlock-cross-service-",".log");
                var process=builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
                boolean finished=process.waitFor(60,TimeUnit.SECONDS);if(!finished)process.destroyForcibly();
                assertThat(finished).as("Cross-service Go test timed out; %s",output).isTrue();
                assertThat(process.exitValue()).as(Files.readString(output)).isZero();
                assertThat(repository.history(target)).hasSize(2);
                assertThat(repository.find(target).orElseThrow().status()).isEqualTo("ACTIVE");
                assertThat(dsl.fetchCount(APP_ORDER)).isOne();
            }finally{fixture.stop(0);grpc.shutdownNow().awaitTermination(5,TimeUnit.SECONDS);}
        } finally {
            try (var connection = DriverManager.getConnection(TEST_URL, TEST_USER, TEST_PASSWORD)) {
                connection.createStatement().execute("drop schema " + schema + " cascade");
            }
        }
    }

    @Configuration @EnableTransactionManagement
    static class Config {
        @Bean DSLContext dsl(DataSource source) {
            return DSL.using(new TransactionAwareDataSourceProxy(source), SQLDialect.POSTGRES,
                    new Settings().withRenderSchema(false));
        }
        @Bean DataSourceTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean UserRepository users(DSLContext dsl) { return new UserRepository(dsl); }
        @Bean UserModerationRepository moderationRepository(DSLContext dsl) { return new UserModerationRepository(dsl); }
        @Bean UserModerationService moderation(UserModerationRepository repository) { return new UserModerationService(repository); }
    }
}

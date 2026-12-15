package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.controller.*;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.repository.*;
import cz.fit.cvut.seatlock.security.*;
import org.jooq.DSLContext;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.*;
import org.springframework.transaction.PlatformTransactionManager;
import java.math.BigDecimal;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import static cz.fit.cvut.seatlock.generated.Tables.*;

/** Explicit standalone fixture. Creates synthetic records only in expendable PostgreSQL 55439. */
public class AdminAnalyticsBrowserFixture extends AuctionPostgresFixture {
    private static AdminAnalyticsBrowserFixture fixture;
    @Profile("analytics-browser-fixture") @Configuration(proxyBeanMethods=false)
    @EnableAutoConfiguration(exclude=org.springframework.boot.graphql.autoconfigure.GraphQlAutoConfiguration.class)
    @Import({AdminAnalyticsController.class,AdminAnalyticsService.class,AdminAnalyticsRepository.class,
            SecurityConfig.class,JWTAuthenticationFilter.class,JWTUtils.class,SeatlockUserDetailsService.class,
            UserRepository.class,GlobalRestExceptionHandler.class})
    static class Web {
        @Bean DSLContext dslContext() { return fixture.dsl; }
        @Bean PlatformTransactionManager transactionManager() { return fixture.manager; }
    }
    public static void main(String[] args) throws Exception {
        fixture=new AdminAnalyticsBrowserFixture();fixture.setup();
        fixture.dsl.update(APP_USER).set(APP_USER.ROLE,"ROLE_ADMIN").where(APP_USER.ID.eq(fixture.other)).execute();
        fixture.dsl.execute("insert into offer_seat(offer_id,seat_id) select offer_id,seat_id from ticket where id=?",fixture.ticket);
        var a=fixture.create(3600);
        var r=fixture.service.reserveBuyNow(fixture.buyer,UUID.randomUUID(),a.id());
        fixture.service.pay(fixture.buyer,UUID.randomUUID(),a.id(),new AuctionPaymentRequest(r.buyNowReservationId()));
        var second=fixture.service.create(fixture.buyer,UUID.randomUUID(),new CreateAuctionRequest(fixture.ticket,3600L));
        var repository=new UserRepository(fixture.dsl);repository.recordSuccessfulLogin(fixture.buyer);
        fixture.dsl.execute("update app_user set registered_at=null where id=?",fixture.seller);
        Runtime.getRuntime().addShutdownHook(new Thread(()->{try{fixture.cleanup();}catch(Exception ignored){}}));
        var context=new SpringApplicationBuilder(Web.class).run("--spring.profiles.active=analytics-browser-fixture",
                "--server.address=127.0.0.1","--server.port=18090","--spring.datasource.url="+fixture.source.getUrl(),
                "--spring.datasource.username=auction_test","--spring.datasource.password=auction_test_only",
                "--spring.elasticsearch.uris=http://127.0.0.1:19200","--spring.ai.openai.api-key=test-only",
                "--security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","--app.cors.allowed-origins=http://localhost:3109",
                "--spring.main.banner-mode=off","--logging.level.root=WARN","--logging.level.org.jooq.tools.LoggerListener=OFF");
        var principal=context.getBean(SeatlockUserDetailsService.class).loadUserByUsername(fixture.other+"@example.invalid");
        var jwt=context.getBean(JWTUtils.class);var json=new tools.jackson.databind.ObjectMapper();
        Path credentials=Path.of("/private/tmp/seatlock-analytics-browser-credentials.json");
        Files.writeString(credentials,json.writeValueAsString(Map.of("cookieAccessToken",jwt.generateToken(principal),
                "apiUrl","http://127.0.0.1:18090","schema",fixture.schema,"user",Map.of("id",fixture.other,"email",principal.getUsername(),
                        "name","Analytics","surname","Administrator","role","ROLE_ADMIN"))));
        Files.setPosixFilePermissions(credentials,PosixFilePermissions.fromString("rw-------"));
        System.out.println("Isolated Analytics browser fixture ready on 18090");
    }
}

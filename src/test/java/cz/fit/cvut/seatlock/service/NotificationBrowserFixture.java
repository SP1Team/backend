package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.controller.NotificationController;
import cz.fit.cvut.seatlock.repository.UserRepository;
import cz.fit.cvut.seatlock.security.*;
import org.jooq.DSLContext;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.nio.file.*;
import java.util.UUID;

/** Opt-in real HTTP/SSE browser fixture. Uses only the disposable PostgreSQL fixture on 55439. */
public class NotificationBrowserFixture extends AuctionPostgresFixture {
    private static NotificationBrowserFixture fixture;
    @Profile("notification-browser-fixture")
    @Configuration(proxyBeanMethods=false)
    @EnableAutoConfiguration(exclude=org.springframework.boot.graphql.autoconfigure.GraphQlAutoConfiguration.class)
    @EnableScheduling
    @Import({NotificationController.class,NotificationService.class,NotificationStream.class,SecurityConfig.class,
            JWTAuthenticationFilter.class,JWTUtils.class,SeatlockUserDetailsService.class,UserRepository.class,Commands.class})
    static class Web {
        @Bean DSLContext dslContext() { return fixture.dsl; }
        @Bean PlatformTransactionManager transactionManager() { return fixture.manager; }
    }
    @Profile("notification-browser-fixture")
    @RestController
    static class Commands {
        @PostMapping("/api/smoke/emit")
        Object emit(@AuthenticationPrincipal SeatlockUserDetails user) {
            return new TransactionTemplate(fixture.manager).execute(tx -> NotificationPublisher.publish(fixture.dsl,user.getId(),"browser:"+UUID.randomUUID(),
                    "NEW_BID","New auction bid","A real committed PostgreSQL notification.","AUCTION",fixture.auctionId,"/auctions/"+fixture.auctionId,fixture.dbNow()));
        }
    }
    UUID auctionId;
    public static void main(String[] args) throws Exception {
        fixture=new NotificationBrowserFixture();fixture.setup();
        Runtime.getRuntime().addShutdownHook(new Thread(()->{try {fixture.cleanup();} catch(Exception ignored) {}}));
        fixture.auctionId=fixture.create(3600).id();fixture.bid(fixture.buyer,fixture.auctionId,"450");
        var context=new SpringApplicationBuilder(Web.class).run(
                "--spring.profiles.active=notification-browser-fixture","--server.address=127.0.0.1","--server.port=18088",
                "--spring.datasource.url="+fixture.source.getUrl(),"--spring.datasource.username=auction_test","--spring.datasource.password=auction_test_only",
                "--spring.elasticsearch.uris=http://127.0.0.1:19200","--spring.ai.openai.api-key=test-only",
                "--security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","--app.cors.allowed-origins=http://localhost:3107",
                "--spring.main.banner-mode=off","--logging.level.root=WARN","--logging.level.org.jooq.tools.LoggerListener=OFF");
        var user=context.getBean(SeatlockUserDetailsService.class).loadUserByUsername(fixture.seller+"@example.invalid");
        var token=context.getBean(JWTUtils.class).generateToken(user);
        Files.writeString(Path.of("/tmp/seatlock-notification-browser-credentials.json"),
                "{\"cookieAccessToken\":\""+token+"\",\"user\":{\"id\":\""+fixture.seller+"\",\"email\":\""+user.getUsername()+"\",\"name\":\"Fixture\",\"surname\":\"User\",\"role\":\"ROLE_CUSTOMER\"},\"auctionId\":\""+fixture.auctionId+"\"}");

        System.out.println("Isolated notification browser fixture ready on 18088");
    }
}

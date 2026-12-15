package cz.fit.cvut.seatlock.service;
import cz.fit.cvut.seatlock.controller.*;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.repository.*;
import cz.fit.cvut.seatlock.security.*;
import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import org.jooq.DSLContext;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import static cz.fit.cvut.seatlock.generated.Tables.*;

/** Explicit standalone fixture: real PostgreSQL, Redis, Go, HTTP, gRPC and SSE on isolated ports. */
public class WaitingListBrowserFixture extends AuctionPostgresFixture {
 private static WaitingListBrowserFixture fixture;
 static final String TOKEN="isolated-waiting-list-token";
 static String goUrl;
 @Profile("waiting-browser-fixture") @Configuration(proxyBeanMethods=false)
 @EnableAutoConfiguration(exclude=org.springframework.boot.graphql.autoconfigure.GraphQlAutoConfiguration.class)
 @EnableScheduling
 @Import({WaitingListController.class,WaitingListService.class,WaitingListChanges.class,WaitingListJob.class,SocketAvailabilityClient.class,
 NotificationController.class,NotificationService.class,NotificationStream.class,SecurityConfig.class,JWTAuthenticationFilter.class,JWTUtils.class,
 SeatlockUserDetailsService.class,UserRepository.class,GlobalRestExceptionHandler.class,Commands.class})
 static class Web {
  @Bean DSLContext dslContext(){return fixture.dsl;}
  @Bean PlatformTransactionManager transactionManager(){return fixture.manager;}
 }
 @Profile("waiting-browser-fixture") @RestController
 static class Commands {
  @PostMapping("/api/smoke/{action}") Object action(@PathVariable String action,@AuthenticationPrincipal SeatlockUserDetails principal)throws Exception {
   switch(action){
    case "release","expire","hold" -> go(action);
    case "purchase" -> {fixture.dsl.update(TICKET).set(TICKET.STATUS,"SOLD").where(TICKET.ID.eq(fixture.ticket)).execute();go("purchase");}
    case "reset" -> {fixture.dsl.update(TICKET).set(TICKET.STATUS,"AVAILABLE").where(TICKET.ID.eq(fixture.ticket)).execute();}
    case "auction" -> {fixture.dsl.update(TICKET).set(TICKET.STATUS,"SOLD").where(TICKET.ID.eq(fixture.ticket)).execute();return fixture.create(3600);}
    default -> throw new IllegalArgumentException("Unknown fixture action");
   }return Map.of("ok",true);
  }
 }
 UUID seat;
 static void go(String action)throws Exception {
  var req=HttpRequest.newBuilder(URI.create(goUrl+"/test/"+action+"?event="+fixture.activity+"&seat="+fixture.seat+"&user="+fixture.seller))
   .header("X-Seatlock-Internal-Token",TOKEN).POST(HttpRequest.BodyPublishers.noBody()).build();
  if(HttpClient.newHttpClient().send(req,HttpResponse.BodyHandlers.ofString()).statusCode()!=200)throw new IllegalStateException("Go fixture action failed");
 }
 public static void main(String[] args)throws Exception {
  fixture=new WaitingListBrowserFixture();fixture.setup();
  fixture.seat=fixture.dsl.select(TICKET.SEAT_ID).from(TICKET).where(TICKET.ID.eq(fixture.ticket)).fetchSingle(0,UUID.class);
  fixture.dsl.execute("insert into offer_seat(offer_id,seat_id) values(?,?)",fixture.offer,fixture.seat);
  fixture.dsl.update(TICKET).set(TICKET.STATUS,"AVAILABLE").where(TICKET.ID.eq(fixture.ticket)).execute();
  var auth=new InternalGrpcAuthentication();ReflectionTestUtils.setField(auth,"token",TOKEN);
  var grpc=NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1",0)).addService(ServerInterceptors.intercept(new SeatGrpcService(new TicketRepository(fixture.dsl),new UserModerationRepository(fixture.dsl)),auth)).build().start();
  var ready=Path.of("/private/tmp/seatlock-waiting-go-ready");Files.deleteIfExists(ready);
  var process=new ProcessBuilder("go","test","./internal/handler","-run","^TestWaitingListTransportFixture$","-count=1","-timeout=25m")
   .directory(Path.of("/Users/test/Documents/GoProjects/seatlock_sockets").toFile()).redirectErrorStream(true).redirectOutput(Path.of("/private/tmp/seatlock-waiting-go-fixture.log").toFile());
  process.environment().put("WAITING_FIXTURE_GRPC_ADDR","127.0.0.1:"+grpc.getPort());process.environment().put("WAITING_FIXTURE_READY",ready.toString());process.environment().put("SEATLOCK_INTERNAL_TOKEN",TOKEN);process.environment().put("GOCACHE","/private/tmp/seatlock-waiting-go-cache");
  var go=process.start();
  Runtime.getRuntime().addShutdownHook(new Thread(()->{go.descendants().forEach(ProcessHandle::destroy);go.destroy();grpc.shutdownNow();try{fixture.cleanup();}catch(Exception ignored){}}));
  for(int n=0;!Files.exists(ready)&&n<600;n++){if(!go.isAlive())throw new IllegalStateException("Go fixture exited");Thread.sleep(100);}
  goUrl=Files.readString(ready);go("hold");
  var context=new SpringApplicationBuilder(Web.class).run("--spring.profiles.active=waiting-browser-fixture","--server.address=127.0.0.1","--server.port=18089",
   "--spring.datasource.url="+fixture.source.getUrl(),"--spring.datasource.username=auction_test","--spring.datasource.password=auction_test_only",
   "--spring.elasticsearch.uris=http://127.0.0.1:19200","--spring.ai.openai.api-key=test-only","--security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
   "--SOCKET_INTERNAL_URL="+goUrl,"--SEATLOCK_INTERNAL_TOKEN="+TOKEN,"--app.cors.allowed-origins=http://localhost:3108","--spring.main.banner-mode=off","--logging.level.root=WARN","--logging.level.org.jooq.tools.LoggerListener=OFF");
  var users=context.getBean(SeatlockUserDetailsService.class);var jwt=context.getBean(JWTUtils.class);var json=new tools.jackson.databind.ObjectMapper();
  var user=users.loadUserByUsername(fixture.buyer+"@example.invalid");var other=users.loadUserByUsername(fixture.other+"@example.invalid");
  Files.writeString(Path.of("/private/tmp/seatlock-waiting-browser-credentials.json"),json.writeValueAsString(Map.of("cookieAccessToken",jwt.generateToken(user),"secondCookieAccessToken",jwt.generateToken(other),"activityId",fixture.activity,"seatId",fixture.seat,"user",Map.of("id",fixture.buyer,"email",user.getUsername(),"name","Fixture","surname","User","role","ROLE_CUSTOMER"))));
  System.out.println("Isolated Waiting List browser fixture ready on 18089");
 }
}

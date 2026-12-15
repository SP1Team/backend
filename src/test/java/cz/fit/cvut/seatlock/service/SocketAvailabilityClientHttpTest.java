package cz.fit.cvut.seatlock.service;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class SocketAvailabilityClientHttpTest {
 @Test void invalidLegacyIdentifiersDoNotPoisonValidEventsAndInternalRequestsAreAuthenticated()throws Exception{
  var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var acknowledged=new ArrayList<String>();
  UUID event=UUID.randomUUID(),seat=UUID.randomUUID(),owner=UUID.randomUUID();
  server.createContext("/internal/waiting-list",exchange->{
   if(!"fixture-token".equals(exchange.getRequestHeaders().getFirst("X-Seatlock-Internal-Token"))){exchange.sendResponseHeaders(401,-1);exchange.close();return;}
   if(exchange.getRequestMethod().equals("DELETE")){acknowledged.add(exchange.getRequestURI().getPath());exchange.sendResponseHeaders(204,-1);exchange.close();return;}
   var text="[{\"id\":\"1-0\",\"eventId\":\"event\",\"seatId\":\"seat\",\"ownerId\":\"owner\",\"occurredAt\":1,\"reason\":\"EXPIRED\"},{\"id\":\"2-0\",\"eventId\":\""+event+"\",\"seatId\":\""+seat+"\",\"ownerId\":\""+owner+"\",\"occurredAt\":2,\"reason\":\"CANCELLED\"}]";
   byte[] body=text.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
  });server.start();try{
   var client=new SocketAvailabilityClient();ReflectionTestUtils.setField(client,"baseUrl","http://127.0.0.1:"+server.getAddress().getPort());ReflectionTestUtils.setField(client,"token","wrong");assertThatThrownBy(client::events).isInstanceOf(IllegalStateException.class);
   ReflectionTestUtils.setField(client,"token","fixture-token");assertThat(client.events()).containsExactly(new SocketAvailabilityClient.Release("2-0",event,seat,owner,2,"CANCELLED"));assertThat(acknowledged).containsExactly("/internal/waiting-list/events/1-0");
  }finally{server.stop(0);}
 }
}

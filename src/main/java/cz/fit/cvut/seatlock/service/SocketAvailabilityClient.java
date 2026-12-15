package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.exception.AuctionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

@Component
public class SocketAvailabilityClient {
 private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
 private final ObjectMapper json=new ObjectMapper();
 @Value("${SOCKET_INTERNAL_URL:http://localhost:8081}") private String baseUrl;
 @Value("${SEATLOCK_INTERNAL_TOKEN:}") private String token;
 public record Release(String id,UUID eventId,UUID seatId,UUID ownerId,long occurredAt,String reason) {}
 public record Snapshot(Set<UUID> reserved,String cursor) {}
 public Snapshot snapshot(UUID event){
  try{return json.readValue(request("GET","/activities/"+event+"/snapshot"),Snapshot.class);}
  catch(Exception e){throw unavailable();}
 }
 public Set<UUID> reserved(UUID event) {
  try {return new HashSet<>(Arrays.asList(json.readValue(request("GET","/activities/"+event+"/reserved"),UUID[].class)));}
  catch(Exception e){throw unavailable();}
 }
 private record TransportRelease(String id,String eventId,String seatId,String ownerId,long occurredAt,String reason) {}
 public List<Release> events() throws Exception {
  var result=new ArrayList<Release>();
  for(var event:json.readValue(request("GET","/events"),TransportRelease[].class)){
   if(event.id()==null || !event.id().matches("[0-9]+-[0-9]+"))throw new IllegalStateException("Invalid outbox identity");
   try{
    if(event.eventId()==null || event.seatId()==null || event.ownerId()==null || event.reason()==null || event.occurredAt()<0 || !Set.of("CANCELLED","EXPIRED").contains(event.reason()))throw new IllegalArgumentException("Invalid release");
    result.add(new Release(event.id(),UUID.fromString(event.eventId()),UUID.fromString(event.seatId()),UUID.fromString(event.ownerId()),event.occurredAt(),event.reason()));
   }catch(IllegalArgumentException ex){
    // Legacy invalid identifiers must not poison the whole durable stream. No business entity can match them.
    acknowledge(event.id());
    org.slf4j.LoggerFactory.getLogger(SocketAvailabilityClient.class).warn("Discarded invalid legacy availability event");
   }
  }return result;
 }
 public void acknowledge(String id) throws Exception {request("DELETE","/events/"+id);}
 private String request(String method,String path) throws Exception {
  if(token==null || token.isBlank()) throw new IllegalStateException("Internal authentication is required");
  var req=HttpRequest.newBuilder(URI.create(baseUrl+"/internal/waiting-list"+path)).timeout(Duration.ofSeconds(3))
   .header("X-Seatlock-Internal-Token",token).method(method,HttpRequest.BodyPublishers.noBody()).build();
  var res=http.send(req,HttpResponse.BodyHandlers.ofString());
  if(res.statusCode()!=200 && res.statusCode()!=204) throw new IllegalStateException("Availability service unavailable");
  return res.body();
 }
 private AuctionException unavailable(){return new AuctionException(HttpStatus.SERVICE_UNAVAILABLE,"AVAILABILITY_UNAVAILABLE","Ticket availability is temporarily unavailable. Please try again.");}
}

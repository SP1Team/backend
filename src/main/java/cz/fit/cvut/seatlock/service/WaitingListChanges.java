package cz.fit.cvut.seatlock.service;

import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;

@Service
public class WaitingListChanges {
 private final DSLContext dsl; private final SocketAvailabilityClient sockets;
 public WaitingListChanges(DSLContext dsl,SocketAvailabilityClient sockets){this.dsl=dsl;this.sockets=sockets;}
 @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
 public Set<UUID> before(UUID event){dsl.fetch("select id from activity where id=? for update",event);return offered(event);}
 private Set<UUID> offered(UUID event){return new HashSet<>(dsl.fetch("select distinct os.seat_id from offer_seat os join offer f on f.id=os.offer_id where f.activity_id=?",event).getValues(0,UUID.class));}
 @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
 public void added(UUID event,Set<UUID> before){
  var added=offered(event);added.removeAll(before);if(added.isEmpty())return;
  WaitingListService.deactivate(dsl,event);
  if(dsl.fetchOne("select count(*) from waiting_list_subscription where activity_id=? and status='ACTIVE'",event).get(0,Long.class)==0)return;
  added.removeAll(dsl.fetch("select t.seat_id from ticket t join offer f on f.id=t.offer_id where f.activity_id=? and t.status='SOLD'",event).getValues(0,UUID.class));
  if(added.isEmpty())return;added.removeAll(sockets.reserved(event));if(added.isEmpty())return;
  publish(dsl,event,"additional:"+UUID.randomUUID(),null,null,"ADDITIONAL_TICKETS",now(),null);
 }
 public static void auction(DSLContext dsl,UUID event,UUID auction,UUID seller,LocalDateTime at){publish(dsl,event,"auction:"+auction,seller,auction,"NEW_AUCTION",at,null);}
 static void publish(DSLContext dsl,UUID event,String key,UUID exclude,UUID auction,String reason,LocalDateTime at,String streamId){
  WaitingListService.deactivate(dsl,event);
  String[] cursor=streamId==null?new String[]{"0","0"}:streamId.split("-");
  var recipients=dsl.fetch("select w.user_id from waiting_list_subscription w join activity a on a.id=w.activity_id where w.activity_id=? and w.status='ACTIVE' and a.cancelled_at is null and (a.date+a.end_time) at time zone 'Europe/Prague'>clock_timestamp() and (?::uuid is null or w.user_id<>?) and (?::text is null or (split_part(w.availability_cursor,'-',1)::numeric,split_part(w.availability_cursor,'-',2)::numeric) < (?::numeric,?::numeric)) order by w.user_id",event,exclude,exclude,streamId,cursor[0],cursor[1]).getValues(0,UUID.class);
  for(var user:recipients) NotificationPublisher.publish(dsl,user,"waiting:"+key,"WAITING_LIST_TICKET_AVAILABLE","Tickets are available",reason.equals("NEW_AUCTION")?"A ticket for an event on your waiting list is on auction.":"Tickets for an event on your waiting list are available.",auction==null?"ACTIVITY":"AUCTION",auction==null?event:auction,auction==null?"/event/"+event+"/seatmap":"/auctions/"+auction,at);
 }
 private LocalDateTime now(){return dsl.fetchOne("select timezone('UTC',clock_timestamp())").get(0,LocalDateTime.class);}
 @Transactional
 public void release(SocketAvailabilityClient.Release e){
  // Every event is immutable and replay safe across instances, retries and Redis/Java restarts.
  if(dsl.fetchOne("select id from activity where id=? for update",e.eventId())==null)return;
  if(dsl.execute("insert into waiting_list_delivery(event_key) values(?) on conflict do nothing","redis:"+e.id())==0)return;
  if(dsl.fetchOne("select count(*) from ticket t join offer f on f.id=t.offer_id where f.activity_id=? and t.seat_id=? and t.status='SOLD'",e.eventId(),e.seatId()).get(0,Long.class)>0)return;
  if(!offered(e.eventId()).contains(e.seatId()))return;
  if(sockets.reserved(e.eventId()).contains(e.seatId()))return;
  if(!Set.of("CANCELLED","EXPIRED").contains(e.reason()))throw new IllegalArgumentException("Unknown availability reason");
  publish(dsl,e.eventId(),"redis:"+e.id(),null,null,e.reason(),now(),e.id());
 }
 @Transactional
 public void expire(UUID event){dsl.fetch("select id from activity where id=? for update",event);WaitingListService.deactivate(dsl,event);}
 public List<UUID> expired(){return dsl.fetch("select distinct a.id from activity a join waiting_list_subscription w on w.activity_id=a.id where w.status='ACTIVE' and (a.cancelled_at is not null or (a.date+a.end_time) at time zone 'Europe/Prague'<=clock_timestamp()) order by a.id").getValues(0,UUID.class);}
}

package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.AuctionException;
import org.jooq.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;

@Service
@Transactional
public class WaitingListService {
 private final DSLContext dsl;
 private final SocketAvailabilityClient sockets;
 public WaitingListService(DSLContext dsl,SocketAvailabilityClient sockets){this.dsl=dsl;this.sockets=sockets;}
 public WaitingListState state(UUID user,UUID event){var a=lock(event);deactivate(event);return stateLocked(user,a);}
 public WaitingListState join(UUID user,UUID event){
  requireUser(user);var a=lock(event);deactivate(event);
  var existing=dsl.fetchOne("select status from waiting_list_subscription where user_id=? and activity_id=?",user,event);
  if(existing!=null && "ACTIVE".equals(existing.get(0))) return stateLocked(user,a);
  // Start eligibility interval before reading Redis. The event lock blocks release deliveries until commit.
  var joined=now();var snapshot=sockets.snapshot(event);var current=stateLocked(user,a,snapshot);
  if(!current.eligible()) throw new AuctionException(HttpStatus.CONFLICT,"WAITING_LIST_NOT_ELIGIBLE",current.reason());
  dsl.execute("insert into waiting_list_subscription(user_id,activity_id,status,joined_at,updated_at,availability_cursor) values(?,?,'ACTIVE',?,?,?) on conflict(user_id,activity_id) do update set status='ACTIVE',joined_at=excluded.joined_at,updated_at=excluded.updated_at,availability_cursor=excluded.availability_cursor",user,event,joined,joined,snapshot.cursor());
  return new WaitingListState(current.activityId(),current.activityName(),current.date(),current.startTime(),current.endTime(),"ACTIVE",true,current.eligible(),current.availableSeatCount(),current.saleSeatCount(),current.reason(),current.purchaseLink(),joined.toInstant(ZoneOffset.UTC));
 }
 @Transactional(noRollbackFor=AuctionException.class)
 public WaitingListState leave(UUID user,UUID event){
  requireUser(user);var a=lock(event);deactivate(event);
  dsl.execute("update waiting_list_subscription set status='LEFT',updated_at=timezone('UTC',clock_timestamp()) where user_id=? and activity_id=? and status='ACTIVE'",user,event);
  // Unsubscription remains available during a Go outage; no fabricated availability is returned.
  return stateLocked(user,a);
 }
 public WaitingListPage mine(UUID user,int page,int size){
  requireUser(user);if(page<0||size<1||size>100||page>Integer.MAX_VALUE/size)throw new AuctionException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Invalid page or size (1..100)");
  long total=dsl.fetchOne("select count(*) from waiting_list_subscription where user_id=?",user).get(0,Long.class);
  var ids=dsl.fetch("select activity_id from waiting_list_subscription where user_id=? order by updated_at desc,activity_id limit ? offset ?",user,size,page*size).getValues(0,UUID.class);
  // Consistent lock order across multi-event requests, independent of display order.
  var states=new HashMap<UUID,WaitingListState>();for(var id:ids.stream().sorted().toList())states.put(id,state(user,id));
  return new WaitingListPage(ids.stream().map(states::get).toList(),total,(total+size-1)/size,page,size);
 }
 private WaitingListState stateLocked(UUID user,org.jooq.Record a){return stateLocked(user,a,null);}
 private WaitingListState stateLocked(UUID user,org.jooq.Record a,SocketAvailabilityClient.Snapshot snapshot){
  UUID id=a.get("id",UUID.class);
  var sub=user==null?null:dsl.fetchOne("select status,joined_at from waiting_list_subscription where user_id=? and activity_id=?",user,id);
  String status=sub==null?"NONE":sub.get(0,String.class);
  String reason=a.get("cancelled_at")!=null?"EVENT_CANCELLED":Boolean.TRUE.equals(a.get("ended",Boolean.class))?"EVENT_ENDED":null;
  var seats=dsl.fetch("select os.seat_id from offer_seat os join offer f on f.id=os.offer_id where f.activity_id=? union select t.seat_id from ticket t join offer f on f.id=t.offer_id where f.activity_id=? and t.status='SOLD'",id,id).getValues(0,UUID.class);
  long available=0;
  if(reason==null && !seats.isEmpty()){
   var sold=new HashSet<>(dsl.fetch("select t.seat_id from ticket t join offer f on f.id=t.offer_id where f.activity_id=? and t.status='SOLD'",id).getValues(0,UUID.class));
   var unsold=new HashSet<>(seats);unsold.removeAll(sold);
   // SQL-only sold-out requires no Go dependency. Unsold seats require a real live hold snapshot.
   if(!unsold.isEmpty()){unsold.removeAll(snapshot==null?sockets.reserved(id):snapshot.reserved());available=unsold.size();}
   available+=dsl.fetchOne("select count(*) from auction x join ticket t on t.id=x.ticket_id join offer f on f.id=t.offer_id where f.activity_id=? and x.status='ACTIVE' and x.ends_at>timezone('UTC',clock_timestamp())",id).get(0,Long.class);
  }
  if(reason==null && dsl.fetchOne("select (date+end_time) at time zone 'Europe/Prague' <= clock_timestamp() from activity where id=?",id).get(0,Boolean.class)){deactivate(id);reason="EVENT_ENDED";if("ACTIVE".equals(status))status="EVENT_ENDED";}
  if(reason==null)reason=seats.isEmpty()?"SALES_NOT_OPEN":available>0?"TICKETS_AVAILABLE":null;
  return new WaitingListState(id,a.get("name",String.class),a.get("date",LocalDate.class),a.get("start_time",LocalTime.class),a.get("end_time",LocalTime.class),status,"ACTIVE".equals(status),reason==null,available,seats.size(),reason,"/event/"+id+"/seatmap",sub==null?null:sub.get(1,LocalDateTime.class).toInstant(ZoneOffset.UTC));
 }
 private org.jooq.Record lock(UUID event){var a=dsl.fetchOne("select a.*,(a.date+a.end_time) at time zone 'Europe/Prague' <= clock_timestamp() as ended from activity a where id=? for update",event);if(a==null)throw new AuctionException(HttpStatus.NOT_FOUND,"ACTIVITY_NOT_FOUND","Event not found");return a;}
 private void deactivate(UUID event){deactivate(dsl,event);}
 static void deactivate(DSLContext dsl,UUID event){dsl.execute("update waiting_list_subscription w set status=case when a.cancelled_at is not null then 'EVENT_CANCELLED' else 'EVENT_ENDED' end,updated_at=timezone('UTC',clock_timestamp()) from activity a where w.activity_id=a.id and a.id=? and w.status='ACTIVE' and (a.cancelled_at is not null or (a.date+a.end_time) at time zone 'Europe/Prague' <= clock_timestamp())",event);}
 private LocalDateTime now(){return dsl.fetchOne("select timezone('UTC',clock_timestamp())").get(0,LocalDateTime.class);}
 private void requireUser(UUID user){if(user==null||!dsl.fetchExists(org.jooq.impl.DSL.table("app_user"),org.jooq.impl.DSL.field("id").eq(user)))throw new AuctionException(HttpStatus.UNAUTHORIZED,"UNAUTHORIZED","Authentication is required");}
}

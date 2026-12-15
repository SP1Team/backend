package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.repository.*;
import cz.fit.cvut.seatlock.exception.AuctionException;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WaitingListPostgresTest extends AuctionPostgresFixture {
 SocketAvailabilityClient sockets;
 WaitingListService waiting;
 WaitingListChanges changes;
 UUID seat;
 @BeforeEach void waitingSetup(){
  sockets=mock(SocketAvailabilityClient.class);when(sockets.reserved(any())).thenReturn(Set.of());
  when(sockets.snapshot(any())).thenAnswer(i->new SocketAvailabilityClient.Snapshot(sockets.reserved(i.getArgument(0)),"0-0"));
  waiting=proxy(new WaitingListService(dsl,sockets),WaitingListService.class);
  changes=proxy(new WaitingListChanges(dsl,sockets),WaitingListChanges.class);
  seat=dsl.select(TICKET.SEAT_ID).from(TICKET).where(TICKET.ID.eq(ticket)).fetchSingle(0,UUID.class);
  dsl.execute("insert into offer_seat(offer_id,seat_id) values(?,?)",offer,seat);
 }
 long notices(UUID user){return dsl.fetchOne("select count(*) from notification where user_id=? and type='WAITING_LIST_TICKET_AVAILABLE'",user).get(0,Long.class);}
 SocketAvailabilityClient.Release release(String id,UUID owner,String reason){return new SocketAvailabilityClient.Release(id,activity,seat,owner,Instant.now().plusMillis(5).toEpochMilli(),reason);}
 void available(){dsl.update(TICKET).set(TICKET.STATUS,"AVAILABLE").where(TICKET.ID.eq(ticket)).execute();}
 @Test void noSalePoolIsNotSoldOutAndPublicStateHasNoSubscription(){
  waiting.join(buyer,activity);assertThat(waiting.state(null,activity).subscribed()).isFalse();
  dsl.execute("delete from offer_seat where offer_id=?",offer);
  available();
  assertThat(waiting.state(null,activity).reason()).isEqualTo("SALES_NOT_OPEN");
  assertCode(()->waiting.join(other,activity),"WAITING_LIST_NOT_ELIGIBLE");
 }
 @Test void soldAndRealReservedEligibilityIsIdempotentAndPrivate() throws Exception {
  var results=race(()->waiting.join(buyer,activity),()->waiting.join(buyer,activity));
  assertThat(results).allMatch(WaitingListState.class::isInstance);
  assertThat(dsl.fetchOne("select count(*) from waiting_list_subscription").get(0,Long.class)).isEqualTo(1);
  assertThat(waiting.mine(other,0,20).items()).isEmpty();
  assertThat(waiting.mine(buyer,0,20).items()).hasSize(1);
  waiting.leave(buyer,activity);waiting.leave(buyer,activity);assertThat(waiting.state(buyer,activity).status()).isEqualTo("LEFT");
  available();assertThat(waiting.state(buyer,activity).availableSeatCount()).isEqualTo(1);
  assertCode(()->waiting.join(buyer,activity),"WAITING_LIST_NOT_ELIGIBLE");
  when(sockets.reserved(activity)).thenReturn(Set.of(seat));assertThat(waiting.join(buyer,activity).subscribed()).isTrue();
  when(sockets.reserved(activity)).thenThrow(new AuctionException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"AVAILABILITY_UNAVAILABLE","Unavailable"));
  assertCode(()->waiting.state(buyer,activity),"AVAILABILITY_UNAVAILABLE");
  assertCode(()->waiting.leave(buyer,activity),"AVAILABILITY_UNAVAILABLE");
  assertThat(dsl.fetchOne("select status from waiting_list_subscription where user_id=?",buyer).get(0)).isEqualTo("LEFT");
 }
 @Test void cancellationExpiryAllSubscribersAndReplayPersist() throws Exception {
  waiting.join(buyer,activity);waiting.join(other,activity);waiting.join(seller,activity);available();
  var event=release("100-1",seller,"CANCELLED");
  race(()->{changes.release(event);return true;},()->{changes.release(event);return true;});
  assertThat(notices(buyer)).isEqualTo(1);assertThat(notices(other)).isEqualTo(1);assertThat(notices(seller)).isEqualTo(1);
  assertThat(waiting.state(buyer,activity).subscribed()).isTrue();
  changes=proxy(new WaitingListChanges(dsl,sockets),WaitingListChanges.class);changes.release(event);
  changes.release(release("100-2",seller,"EXPIRED"));assertThat(notices(buyer)).isEqualTo(2);assertThat(notices(seller)).isEqualTo(2);
  assertThat(dsl.fetchOne("select link from notification where user_id=? limit 1",buyer).get(0)).isEqualTo("/event/"+activity+"/seatmap");
 }
 @Test void temporarySnapshotFailureRollsBackReceiptAndRetryDeliversOnce(){
  waiting.join(buyer,activity);available();var event=release("500-1",seller,"CANCELLED");
  when(sockets.reserved(activity)).thenThrow(new IllegalStateException("Unavailable"));
  assertThatThrownBy(()->changes.release(event)).isInstanceOf(IllegalStateException.class);
  assertThat(dsl.fetchOne("select count(*) from waiting_list_delivery").get(0,Long.class)).isZero();assertThat(notices(buyer)).isZero();
  doReturn(Set.of()).when(sockets).reserved(activity);changes.release(event);changes.release(event);assertThat(notices(buyer)).isEqualTo(1);
 }
 @Test void lateEventsDoNotReachNewOrLeftSubscribersOrPurchasedOrReheldSeats(){
  doReturn(new SocketAvailabilityClient.Snapshot(Set.of(),"200-1")).when(sockets).snapshot(activity);
  waiting.join(buyer,activity);var early=new SocketAvailabilityClient.Release("200-1",activity,seat,seller,1,"CANCELLED");
  available();changes.release(early);assertThat(notices(buyer)).isZero();
  changes.release(release("200-2",seller,"CANCELLED"));assertThat(notices(buyer)).isEqualTo(1);
  when(sockets.reserved(activity)).thenReturn(Set.of(seat));changes.release(release("200-3",seller,"EXPIRED"));assertThat(notices(buyer)).isEqualTo(1);
  when(sockets.reserved(activity)).thenReturn(Set.of());dsl.update(TICKET).set(TICKET.STATUS,"SOLD").where(TICKET.ID.eq(ticket)).execute();
  changes.release(release("200-4",seller,"EXPIRED"));assertThat(notices(buyer)).isEqualTo(1);
  available();waiting.leave(buyer,activity);changes.release(release("200-5",seller,"CANCELLED"));assertThat(notices(buyer)).isEqualTo(1);
 }
 @Test void eventLockClosesSnapshotCommitGap() throws Exception {
  available();when(sockets.reserved(activity)).thenAnswer(invocation->{
   assertThat(dsl.fetchOne("select count(*) from waiting_list_subscription").get(0,Long.class)).isZero();
   return Set.of(seat);
  });
  var start=new java.util.concurrent.CountDownLatch(1);var proceed=new java.util.concurrent.CountDownLatch(1);
  var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
  try {
   when(sockets.reserved(activity)).thenAnswer(i->{start.countDown();proceed.await(5,java.util.concurrent.TimeUnit.SECONDS);return Set.of(seat);});
   var joined=pool.submit(()->waiting.join(buyer,activity));assertThat(start.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   var event=release("300-1",seller,"CANCELLED");
   var delivered=pool.submit(()->changes.release(event));
   when(sockets.reserved(activity)).thenReturn(Set.of());proceed.countDown();assertThat(joined.get().subscribed()).isTrue();delivered.get();assertThat(notices(buyer)).isEqualTo(1);
  } finally {proceed.countDown();pool.shutdownNow();}
 }
 @Test void cancelledAndPragueEndedDeactivateAndCannotReceiveOrRejoin(){
  waiting.join(buyer,activity);dsl.update(ACTIVITY).set(ACTIVITY.CANCELLED_AT,dbNow()).where(ACTIVITY.ID.eq(activity)).execute();
  assertThat(waiting.state(buyer,activity).status()).isEqualTo("EVENT_CANCELLED");available();changes.release(release("400-1",seller,"EXPIRED"));assertThat(notices(buyer)).isZero();
  assertCode(()->waiting.join(buyer,activity),"WAITING_LIST_NOT_ELIGIBLE");
  dsl.update(ACTIVITY).set(ACTIVITY.CANCELLED_AT,(LocalDateTime)null).where(ACTIVITY.ID.eq(activity)).execute();
  dsl.update(TICKET).set(TICKET.STATUS,"SOLD").where(TICKET.ID.eq(ticket)).execute();waiting.join(buyer,activity);
  var prague=ZonedDateTime.now(ZoneId.of("Europe/Prague")).minusMinutes(1);
  dsl.execute("update activity set date=?,start_time=?,end_time=? where id=?",prague.toLocalDate(),prague.toLocalTime().minusMinutes(10),prague.toLocalTime(),activity);
  assertThat(waiting.state(buyer,activity).status()).isEqualTo("EVENT_ENDED");assertThat(waiting.state(buyer,activity).reason()).isEqualTo("EVENT_ENDED");
 }
 @Test void actualNewAuctionNotifiesAllExceptSellerAndIsIdempotent(){
  for(var user:List.of(seller,buyer,other))waiting.join(user,activity);
  UUID key=UUID.randomUUID();var request=new CreateAuctionRequest(ticket,3600L);
  var a=service.create(seller,key,request);service.create(seller,key,request);
  assertThat(notices(buyer)).isEqualTo(1);assertThat(notices(other)).isEqualTo(1);assertThat(notices(seller)).isZero();
  assertThat(dsl.fetchOne("select link from notification where user_id=?",buyer).get(0)).isEqualTo("/auctions/"+a.id());
  assertThat(waiting.state(null,activity).eligible()).isFalse();assertThat(waiting.state(null,activity).availableSeatCount()).isEqualTo(1);
 }
 @Test void actualAdditionalOfferPathNotifiesAndRepriceDoesNot(){
  waiting.join(buyer,activity);waiting.join(other,activity);
  UUID extra=UUID.randomUUID();dsl.insertInto(SEAT).set(SEAT.ID,extra).set(SEAT.HALL_ID,hall).set(SEAT.ROW_NUMBER,2).set(SEAT.SEAT_NUMBER,1).execute();
  var activities=new ActivityService(new ActivityRepository(dsl),null,null,null,new SeatRepository(dsl),new TicketRepository(dsl),new OfferRepository(dsl),null,null);
  ReflectionTestUtils.setField(activities,"waitingList",changes);var actual=proxy(activities,ActivityService.class);
  actual.setOffers(activity,new SetOffersInput(List.of(new TicketTypeInput("VIP",new java.math.BigDecimal("700"))),List.of(new RowOfferInput(2,"VIP"))));
  assertThat(notices(buyer)).isEqualTo(1);assertThat(notices(other)).isEqualTo(1);
  new TransactionTemplate(manager).executeWithoutResult(tx->{var before=changes.before(activity);dsl.execute("update offer set price=price+1 where activity_id=?",activity);changes.added(activity,before);});
  assertThat(notices(buyer)).isEqualTo(1);
 }
}

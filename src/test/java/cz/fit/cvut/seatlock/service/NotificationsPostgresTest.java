package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.AuctionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="SEATLOCK_AUCTION_POSTGRES_TESTS",matches="true")
class NotificationsPostgresTest extends AuctionPostgresFixture {
    NotificationService inbox() { return proxy(new NotificationService(dsl),NotificationService.class); }
    NotificationReminders reminders() { return proxy(new NotificationReminders(dsl),NotificationReminders.class); }
    List<NotificationResponse> items(UUID user) { return inbox().history(user,0,100).content(); }
    long type(UUID user,String type) { return items(user).stream().filter(n->n.type().equals(type)).count(); }

    @Test void migrationRetainsOldHistoryIdsReadDatesAndDeduplication() throws Exception {
        var a=create(3600);
        var id=UUID.randomUUID();var created=dbNow().minusDays(2);var read=created.plusMinutes(3);
        // Recreate the exact pre-stage-7 schema inside this disposable test schema only.
        dsl.execute("drop trigger bridge_auction_notification on auction_notification");
        dsl.execute("drop function bridge_auction_notification()");
        dsl.execute("drop table notification");
        dsl.execute("delete from databasechangelog where id='v4-notifications'");
        dsl.execute("insert into auction_notification(id,user_id,auction_id,type,message,created_at,read_at) values(?,?,?,'AUCTION_WON','Existing historical message',?,?)",id,buyer,a.id(),created,read);
        try(var connection=source.getConnection()) {
            var database=liquibase.database.DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            try(var migration=new liquibase.Liquibase("db/changelog/changelog-master.xml",new liquibase.resource.ClassLoaderResourceAccessor(),database)) {
                migration.update(new liquibase.Contexts(),new liquibase.LabelExpression());
                migration.update(new liquibase.Contexts(),new liquibase.LabelExpression());
            }
        }
        assertThat(items(buyer)).singleElement().satisfies(n->{
            assertThat(n.id()).isEqualTo(id);assertThat(n.read()).isTrue();
            assertThat(n.createdAt()).isEqualTo(created.toInstant(ZoneOffset.UTC));
            assertThat(n.readAt()).isEqualTo(read.toInstant(ZoneOffset.UTC));
            assertThat(n.message()).isEqualTo("Existing historical message");
        });
        new AuctionPaymentLedger(dsl).notify(buyer,a.id(),"AUCTION_WON","Duplicate historical event",dbNow());
        assertThat(items(buyer)).hasSize(1);
        assertThat(inbox().state(buyer).unreadCount()).isZero();
    }
    @Test void duplicatePublishConcurrentWithReadAllKeepsOneEventAndValidCounts() throws Exception {
        var a=create(3600);
        var result=race(()->new TransactionTemplate(manager).execute(tx->NotificationPublisher.publish(dsl,buyer,"same-event","TEST","Test","Test","AUCTION",a.id(),"/auctions/"+a.id(),dbNow())),
                ()->new TransactionTemplate(manager).execute(tx->NotificationPublisher.publish(dsl,buyer,"same-event","TEST","Test","Test","AUCTION",a.id(),"/auctions/"+a.id(),dbNow())));
        assertThat(result).containsExactlyInAnyOrder(true,false);
        race(()->inbox().readAll(buyer),()->inbox().readAll(buyer));
        assertThat(items(buyer)).hasSize(1);assertThat(inbox().state(buyer).unreadCount()).isZero();
    }
    @Test void bidsAutoResponsesLimitAndRecipientsArePrivateAndReplaySafe() {
        var a=create(3600);
        var key=UUID.randomUUID();
        service.bid(buyer,key,a.id(),new PlaceAuctionBidRequest(new BigDecimal("450")));
        service.bid(buyer,key,a.id(),new PlaceAuctionBidRequest(new BigDecimal("450")));
        assertThat(type(seller,"NEW_BID")).isEqualTo(1);
        service.setAutoBid(buyer,UUID.randomUUID(),a.id(),new SetAutoBidRequest(new BigDecimal("460")));
        bid(other,a.id(),"455");
        assertThat(type(seller,"NEW_BID")).isEqualTo(3);
        assertThat(type(buyer,"OUTBID")).isEqualTo(1);
        assertThat(type(other,"OUTBID")).isEqualTo(1);
        assertThat(type(buyer,"AUTO_BID_LIMIT_REACHED")).isEqualTo(1);
        assertThat(type(other,"AUTO_BID_LIMIT_REACHED")).isZero();
        assertThat(items(seller)).noneMatch(n->n.message().contains("460") || n.message().contains(buyer.toString()));
        service.get(a.id(),buyer); assertThat(type(buyer,"AUTO_BID_LIMIT_REACHED")).isEqualTo(1);
    }
    @Test void historyFullCountOwnersReadAllAndLegacyReadAreConsistent() throws Exception {
        var a=create(3600); bid(buyer,a.id(),"450"); bid(other,a.id(),"455");
        assertThat(inbox().history(seller,0,1).unreadCount()).isEqualTo(2);
        assertThat(inbox().history(seller,1,1).totalElements()).isEqualTo(2);
        var id=items(seller).getFirst().id();
        assertThatThrownBy(()->inbox().read(other,id)).isInstanceOf(AuctionException.class);
        race(()->inbox().read(seller,id),()->inbox().read(seller,id));
        assertThat(inbox().state(seller).unreadCount()).isEqualTo(1);
        inbox().readAll(seller); assertThat(inbox().state(seller).unreadCount()).isZero();
        var won=bidToWin(a.id());
        var legacy=service.notifications(other,0,100).items().stream().filter(n->n.type().equals("AUCTION_WON")).findFirst().orElseThrow();
        inbox().read(other,legacy.id());
        assertThat(service.notifications(other,0,100).items()).filteredOn(n->n.id().equals(legacy.id())).allMatch(n->n.readAt()!=null);
        var legacy2=service.notifications(other,0,100).items().stream().filter(n->n.type().equals("PAYMENT_REQUIRED")).findFirst().orElseThrow();
        service.readNotification(other,legacy2.id());
        assertThat(items(other)).filteredOn(n->n.id().equals(legacy2.id())).allMatch(NotificationResponse::read);
    }
    private AuctionResponse bidToWin(UUID auction) { bid(other,auction,"750"); return service.get(auction,other); }

    @Test void winnersLosersPaymentRequiredNoBidsAndLateExpiryAreCorrect() {
        var a=create(3600); bid(buyer,a.id(),"450"); bid(other,a.id(),"750");
        assertThat(type(other,"AUCTION_WON")).isEqualTo(1);
        assertThat(type(other,"PAYMENT_REQUIRED")).isEqualTo(1);
        assertThat(type(buyer,"AUCTION_LOST")).isEqualTo(1);
        service.finishNextDue(); assertThat(type(other,"AUCTION_WON")).isEqualTo(1);
        UUID ticket2=newTicket(new BigDecimal("500"));
        var b=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(ticket2,3600L));
        past(b.id(),dbNow().minusMinutes(1)); service.finishNextDue();
        assertThat(type(seller,"AUCTION_NO_BIDS")).isEqualTo(1);
        UUID ticket3=newTicket(new BigDecimal("500"));
        var c=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(ticket3,3600L)); bid(buyer,c.id(),"450");
        past(c.id(),dbNow().minusHours(2)); service.finishNextDue();
        assertThat(type(buyer,"AUCTION_WON")).isEqualTo(1);
        assertThat(type(buyer,"PAYMENT_REQUIRED")).isZero();
        assertThat(type(buyer,"AUCTION_VIOLATION")).isEqualTo(1);
        assertThat(type(seller,"PAYMENT_EXPIRED")).isEqualTo(1);
    }
    @Test void remindersAreConcurrentRestartSafeAndSkipClosedAndBuyNow() throws Exception {
        var a=create(300); bid(buyer,a.id(),"450");
        assertThat(type(buyer,"AUCTION_ENDING_SOON")).isEqualTo(1);
        race(()->{service.remind(a.id());return true;},()->{service().remind(a.id());return true;});
        assertThat(type(buyer,"AUCTION_ENDING_SOON")).isEqualTo(1);
        bid(other,a.id(),"750");
        dsl.update(AUCTION).set(AUCTION.PAYMENT_DEADLINE,dbNow().plusMinutes(5)).where(AUCTION.ID.eq(a.id())).execute();
        assertThat(reminders().auctionCandidates()).contains(a.id());
        race(()->{service.remind(a.id());return true;},()->{service().remind(a.id());return true;});
        assertThat(type(other,"PAYMENT_EXPIRING_SOON")).isEqualTo(1);
        assertThat(reminders().auctionCandidates()).doesNotContain(a.id());
        service.pay(other,UUID.randomUUID(),a.id(),null);
        service.remind(a.id());
        assertThat(type(other,"AUCTION_SOLD")).isEqualTo(1);
        assertThat(type(seller,"AUCTION_SOLD")).isEqualTo(1);
        assertThat(inbox().state(seller).unreadCount()).isGreaterThan(0);
    }
    @Test void schedulerChecksTerminalCancelledBuyNowAndExpiredPaymentStates() {
        var a=create(300);bid(buyer,a.id(),"450");
        var reservation=service.reserveBuyNow(other,UUID.randomUUID(),a.id());
        assertThat(reminders().auctionCandidates()).doesNotContain(a.id());
        service.remind(a.id());assertThat(type(other,"AUCTION_ENDING_SOON")).isZero();
        service.pay(other,UUID.randomUUID(),a.id(),new AuctionPaymentRequest(reservation.buyNowReservationId()));
        assertThat(type(buyer,"BUY_NOW_COMPLETED")).isEqualTo(1);
        assertThat(type(other,"AUCTION_SOLD")).isEqualTo(1);
        eventTime(dbNow().plusHours(12).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Europe/Prague")).toLocalDateTime());
        dsl.update(ACTIVITY).set(ACTIVITY.CANCELLED_AT,dbNow()).where(ACTIVITY.ID.eq(activity)).execute();
        new NotificationReminderJob(reminders(),service).run();
        assertThat(type(other,"EVENT_REMINDER")).isZero();
        assertThat(reminders().ticketCandidates()).doesNotContain(ticket);
        service.remind(a.id());assertThat(type(other,"PAYMENT_EXPIRING_SOON")).isZero();
    }
    @Test void eventReminderUsesCurrentPaidOwnerAndHandlesResaleCancellationAndPastEvents() throws Exception {
        eventTime(dbNow().plusHours(12).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Europe/Prague")).toLocalDateTime());
        assertThat(reminders().ticketCandidates()).contains(ticket);
        race(()->{reminders().remindTicket(ticket);return true;},()->{reminders().remindTicket(ticket);return true;});
        assertThat(type(seller,"EVENT_REMINDER")).isEqualTo(1);
        assertThat(reminders().ticketCandidates()).doesNotContain(ticket);
        var a=create(3600); var reserve=service.reserveBuyNow(buyer,UUID.randomUUID(),a.id());
        service.pay(buyer,UUID.randomUUID(),a.id(),new AuctionPaymentRequest(reserve.buyNowReservationId()));
        new NotificationReminderJob(reminders(),service).run(); assertThat(type(buyer,"EVENT_REMINDER")).isEqualTo(1);
        assertThat(items(buyer).stream().filter(n->n.type().equals("EVENT_REMINDER")).findFirst().orElseThrow().link()).startsWith("/my-orders/");
        eventTime(dbNow().minusHours(1)); reminders().remindTicket(ticket);
        assertThat(type(buyer,"EVENT_REMINDER")).isEqualTo(1);
    }
    @Test void futureWaitingListHookIsTransactionalAvailableOnlyAndDeduplicated() {
        var hook=proxy(new WaitingListNotifications(dsl),WaitingListNotifications.class);
        assertThatThrownBy(()->hook.ticketAvailable(ticket,UUID.randomUUID(),List.of(buyer))).isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        dsl.update(TICKET).set(TICKET.STATUS,"AVAILABLE").where(TICKET.ID.eq(ticket)).execute();
        var event=UUID.randomUUID();
        new TransactionTemplate(manager).executeWithoutResult(s->{hook.ticketAvailable(ticket,event,List.of(buyer,buyer,other));hook.ticketAvailable(ticket,event,List.of(buyer));});
        assertThat(type(buyer,"WAITING_LIST_TICKET_AVAILABLE")).isEqualTo(1);
        assertThat(type(other,"WAITING_LIST_TICKET_AVAILABLE")).isEqualTo(1);
        assertThat(type(seller,"WAITING_LIST_TICKET_AVAILABLE")).isZero();
    }
    @Test void committedStateDoesNotExposeRolledBackOrUncommittedEventsAndReconnectHasHistory() throws Exception {
        var a=create(3600); var before=inbox().state(seller);
        var ready=new CountDownLatch(1);var finish=new CountDownLatch(1);
        var pool=Executors.newSingleThreadExecutor();
        try {
            var future=pool.submit(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
                NotificationPublisher.auction(dsl,seller,a.id(),"test:rollback","NEW_BID","New bid","Test",dbNow());
                ready.countDown(); try { finish.await(10,TimeUnit.SECONDS); } catch(InterruptedException e){Thread.currentThread().interrupt();}
                tx.setRollbackOnly();
            }));
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(inbox().state(seller)).isEqualTo(before); finish.countDown(); future.get(10,TimeUnit.SECONDS);
            assertThat(inbox().state(seller)).isEqualTo(before);
            bid(buyer,a.id(),"450");
            assertThat(inbox().state(seller).revision()).isNotEqualTo(before.revision());
            assertThat(inbox().history(seller,0,20).content()).hasSize(1);
        } finally { finish.countDown();pool.shutdownNow(); }
    }
}

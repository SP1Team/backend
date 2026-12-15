package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.enums.AuctionStatus;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.AuctionException;
import cz.fit.cvut.seatlock.repository.OrderRepository;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;

@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="SEATLOCK_AUCTION_POSTGRES_TESTS",matches="true")
class AuctionPaymentsPostgresTest extends AuctionPostgresFixture {
    AuctionResponse won(UUID buyer) {
        var a=create(300); bid(buyer,a.id(),"450"); past(a.id(),dbNow().minusMinutes(1));
        return service.get(a.id(),buyer);
    }
    AuctionResponse reserve(UUID buyer,UUID id) { return service.reserveBuyNow(buyer,UUID.randomUUID(),id); }
    AuctionResponse pay(UUID buyer,UUID id,UUID token) { return service.pay(buyer,UUID.randomUUID(),id,token==null?null:new AuctionPaymentRequest(token)); }
    int count(String table) { return dsl.fetchCount(DSL.table(table)); }
    void expire(UUID id) { dsl.update(AUCTION).set(AUCTION.PAYMENT_DEADLINE,dbNow().minusSeconds(1)).where(AUCTION.ID.eq(id)).execute(); }
    @Test void winPaymentTransfersExactlyOneTicketAndPreservesOriginalOrderAndHistoryAndCanResell() {
        UUID otherTicket=newTicket(new BigDecimal("700")); var a=won(buyer);
        assertThat(Duration.between(a.completedAt(),a.paymentDeadline())).isEqualTo(Duration.ofHours(1));
        assertCode(()->pay(other,a.id(),null),"AUCTION_NOT_FOUND");
        UUID key=UUID.randomUUID(); var paid=service.pay(buyer,key,a.id(),null);
        assertThat(paid.status()).isEqualTo(AuctionStatus.COMPLETED);
        assertThat(paid.paymentAmount()).isEqualByComparingTo("450");
        assertThat(paid.sellerAmount()).isEqualByComparingTo("450"); assertThat(paid.platformCommission()).isZero();
        assertThat(service.pay(buyer,key,a.id(),null).buyerOrderId()).isEqualTo(paid.buyerOrderId());
        assertThat(pay(buyer,a.id(),null).buyerOrderId()).isEqualTo(paid.buyerOrderId());
        assertThat(service.get(a.id(),other).buyerOrderId()).isNull();
        assertThat(dsl.selectFrom(TICKET).where(TICKET.ORDER_ID.eq(paid.buyerOrderId())).fetch()).hasSize(1);
        assertThat(dsl.selectFrom(TICKET).where(TICKET.ID.eq(otherTicket)).fetchSingle().getOrderId()).isEqualTo(order);
        assertThat(dsl.selectFrom(TICKET).where(TICKET.ID.eq(ticket)).fetchSingle().getPurchasePrice()).isEqualByComparingTo("500");
        var orders=new OrderRepository(dsl);
        var original=orders.findByIdAsResponseForUser(order,seller).orElseThrow();
        assertThat(original.tickets()).hasSize(2).anyMatch(t->t.id().equals(ticket)&&t.transferred()).anyMatch(t->t.id().equals(otherTicket)&&!t.transferred());
        assertThat(orders.findByIdAsResponseForUser(paid.buyerOrderId(),buyer).orElseThrow().tickets()).hasSize(1).allMatch(t->!t.transferred());
        assertThat(service.myTickets(seller,0,20).items()).noneMatch(t->t.ticketId().equals(ticket));
        var resale=service.create(buyer,UUID.randomUUID(),new CreateAuctionRequest(ticket,300L));
        assertThat(resale.originalPrice()).isEqualByComparingTo("500");
        var r=reserve(other,resale.id());var soldAgain=pay(other,resale.id(),r.buyNowReservationId());
        assertThat(soldAgain.paymentAmount()).isEqualByComparingTo("875");
        assertThat(orders.findByIdAsResponseForUser(paid.buyerOrderId(),buyer).orElseThrow().tickets()).allMatch(OrderTicketResponse::transferred);
        assertThat(count("auction_sale")).isEqualTo(2); assertThat(count("order_ticket_history")).isEqualTo(2);
    }
    @Test void buyNowWithBidsReservesForOneBuyerPausesBiddingAndPaysExact17515025Percent() {
        var a=create(1800);bid(other,a.id(),"460");
        service.setAutoBid(other,UUID.randomUUID(),a.id(),new SetAutoBidRequest(new BigDecimal("500")));
        var r=reserve(buyer,a.id());
        assertThat(r.status()).isEqualTo(AuctionStatus.BUY_NOW_PENDING);assertThat(r.canPay()).isTrue();
        assertThat(Duration.between(r.serverTime(),r.buyNowDeadline()).toSeconds()).isBetween(598L,600L);
        var publicView=service.get(a.id(),other);assertThat(publicView.buyNowDeadline()).isNotNull();assertThat(publicView.buyNowReservationId()).isNull();
        assertThat(publicView.canBid()).isFalse();assertThat(publicView.canPay()).isFalse();assertThat(publicView.paymentAmount()).isNull();
        assertCode(()->reserve(other,a.id()),"AUCTION_CLOSED"); assertCode(()->bid(other,a.id(),"510"),"AUCTION_CLOSED");
        assertCode(()->service.setAutoBid(other,UUID.randomUUID(),a.id(),new SetAutoBidRequest(new BigDecimal("600"))),"AUCTION_CLOSED");
        assertCode(()->pay(other,a.id(),r.buyNowReservationId()),"RESERVATION_MISMATCH");
        assertCode(()->pay(buyer,a.id(),null),"RESERVATION_MISMATCH");
        var p=pay(buyer,a.id(),r.buyNowReservationId());
        assertThat(p.paymentAmount()).isEqualByComparingTo("875");assertThat(p.sellerAmount()).isEqualByComparingTo("750");assertThat(p.platformCommission()).isEqualByComparingTo("125");
        assertThat(service.history(a.id(),null,0,20).total()).isEqualTo(1);
        assertThat(service.notifications(other,0,20).items()).anyMatch(n->n.type().equals("BUY_NOW_COMPLETED"));
        assertThat(service.notifications(seller,0,20).items()).anyMatch(n->n.type().equals("AUCTION_SOLD"));
        assertThat(service.eligibility(other).unpaidWins()).isZero();
    }
    @Test void cancellationKeepsBidsAndRejectsLateRequestsForAnEarlierReservation() {
        var a=create(1800);bid(buyer,a.id(),"450");var r=reserve(buyer,a.id());
        var released=service.cancelBuyNow(buyer,UUID.randomUUID(),a.id(),new AuctionPaymentRequest(r.buyNowReservationId()));
        assertThat(released.status()).isEqualTo(AuctionStatus.ACTIVE);assertThat(released.currentPrice()).isEqualByComparingTo("450");
        var second=reserve(buyer,a.id()); assertThat(second.buyNowReservationId()).isNotEqualTo(r.buyNowReservationId());
        assertCode(()->pay(buyer,a.id(),r.buyNowReservationId()),"RESERVATION_MISMATCH");
        assertCode(()->service.cancelBuyNow(buyer,UUID.randomUUID(),a.id(),new AuctionPaymentRequest(r.buyNowReservationId())),"RESERVATION_MISMATCH");
        assertThat(service.get(a.id(),buyer).buyNowReservationId()).isEqualTo(second.buyNowReservationId());
    }
    @Test void expiredReservationRestoresBiddingAndEndTimeCreatesOrdinaryWinWithoutExtendingAuction() {
        var a=create(300);bid(other,a.id(),"450");var r=reserve(buyer,a.id());
        assertThat(r.buyNowDeadline()).isEqualTo(a.endsAt());
        dsl.execute("update auction_reservation set created_at=?,expires_at=? where auction_id=?",dbNow().minusMinutes(11),dbNow().minusSeconds(1),a.id());
        service=service(); assertThat(service.finishNextDue()).isTrue();
        assertThat(service.get(a.id(),buyer).status()).isEqualTo(AuctionStatus.ACTIVE);
        assertThat(service.get(a.id(),buyer).endsAt()).isEqualTo(a.endsAt());
        var second=reserve(buyer,a.id());past(a.id(),dbNow().minusSeconds(2));
        dsl.execute("update auction_reservation set created_at=?,expires_at=? where auction_id=?",dbNow().minusMinutes(11),dbNow().minusSeconds(1),a.id());
        assertCode(()->pay(buyer,a.id(),second.buyNowReservationId()),"AUCTION_NOT_FOUND");
        var winner=service.get(a.id(),other);assertThat(winner.status()).isEqualTo(AuctionStatus.AWAITING_PAYMENT);assertThat(winner.canPay()).isTrue();
        assertThat(service.eligibility(buyer).unpaidWins()).isZero();
        assertThat(pay(other,a.id(),null).paymentAmount()).isEqualByComparingTo("450");
    }
    @Test void lateWinPaymentCannotTransferAndCountsOneViolationAndAllowsSellerToRelistWithoutSecondPlace() {
        var a=won(buyer); expire(a.id());
        assertCode(()->pay(buyer,a.id(),null),"PAYMENT_EXPIRED"); service.get(a.id(),buyer);service.finishNextDue();
        assertThat(service.eligibility(buyer).unpaidWins()).isOne();assertThat(count("auction_violation")).isOne();
        assertThat(dsl.selectFrom(TICKET).where(TICKET.ID.eq(ticket)).fetchSingle().getOrderId()).isEqualTo(order);
        assertThat(count("auction_sale")).isZero();
        assertThat(service.notifications(seller,0,20).items()).anyMatch(n->n.type().equals("PAYMENT_EXPIRED"));
        assertThat(create(300).status()).isEqualTo(AuctionStatus.ACTIVE);
    }
    @Test void thirdUnpaidWinRestrictsAllAuctionActionsIndependentlyAndResetsAfterSevenDays() {
        for(int i=0;i<3;i++){var a=won(buyer);expire(a.id());service.get(a.id(),buyer);}
        var e=service.eligibility(buyer);assertThat(e.unpaidWins()).isEqualTo(3);assertThat(e.restrictedUntil()).isNotNull();
        assertThat(Duration.between(e.serverTime(),e.restrictedUntil()).toDays()).isBetween(6L,7L);
        var a=create(300);
        assertCode(()->bid(buyer,a.id(),"450"),"AUCTION_RESTRICTED");assertCode(()->reserve(buyer,a.id()),"AUCTION_RESTRICTED");
        assertCode(()->service.setAutoBid(buyer,UUID.randomUUID(),a.id(),new SetAutoBidRequest(new BigDecimal("500"))),"AUCTION_RESTRICTED");
        assertCode(()->service.create(buyer,UUID.randomUUID(),new CreateAuctionRequest(ticket,300L)),"AUCTION_RESTRICTED");
        assertThat(service.get(a.id(),buyer).canBid()).isFalse();
        var afterBan = new AuctionPaymentLedger(dsl).eligibility(buyer,LocalDateTime.ofInstant(e.restrictedUntil(),ZoneOffset.UTC).plusSeconds(1),3,7);
        assertThat(afterBan.unpaidWins()).isZero();assertThat(afterBan.restrictedUntil()).isNull();
        assertThat(count("auction_violation")).isEqualTo(3);assertThat(count("auction_restriction")).isOne();
        // Audit is append-only. A clock-independent fixture inserts an elapsed older restriction for a fresh account.
        dsl.execute("insert into auction_restriction(id,user_id,started_at,ends_at,reason) values(?,?,?,?,?)",UUID.randomUUID(),other,dbNow().minusDays(8),dbNow().minusDays(1),"UNPAID_WINS_THRESHOLD");
        var reset=service.eligibility(other);assertThat(reset.unpaidWins()).isZero();assertThat(reset.restrictedUntil()).isNull();
        assertThat(bid(other,a.id(),"450")).isNotNull();
    }
    @Test void concurrentBuyNowHasOneWinnerAndConcurrentPaymentsHaveOneOrderAndReceipt() throws Exception {
        var a=create(1800);var reservations=race(()->reserve(buyer,a.id()),()->reserve(other,a.id()));
        assertThat(reservations.stream().filter(AuctionResponse.class::isInstance)).hasSize(1);
        var r=(AuctionResponse)reservations.stream().filter(AuctionResponse.class::isInstance).findFirst().orElseThrow();
        UUID actor=service.get(a.id(),buyer).buyNowReservedByMe()?buyer:other;
        var paid=race(()->pay(actor,a.id(),r.buyNowReservationId()),()->pay(actor,a.id(),r.buyNowReservationId()));
        assertThat(paid).allMatch(AuctionResponse.class::isInstance); assertThat(count("auction_sale")).isOne();assertThat(dsl.fetchCount(APP_ORDER)).isEqualTo(2);
    }
    @Test void paymentVersusExpiryAndDuplicateWorkersNeverDoubleTransferOrStrike() throws Exception {
        var a=won(buyer);expire(a.id());
        var results=race(()->pay(buyer,a.id(),null),()->service.finishNextDue(),()->service().get(a.id(),buyer));
        assertThat(results.stream().filter(AuctionException.class::isInstance)).hasSize(1);
        assertThat(count("auction_violation")).isOne();assertThat(count("auction_sale")).isZero();
    }
    @Test void cancellationVersusPaymentIsAtomicAndNeverLeavesCompletedWithoutReceipt() throws Exception {
        var a=create(1800);var r=reserve(buyer,a.id());
        race(()->pay(buyer,a.id(),r.buyNowReservationId()),()->service.cancelBuyNow(buyer,UUID.randomUUID(),a.id(),new AuctionPaymentRequest(r.buyNowReservationId())));
        var after=service.get(a.id(),buyer);
        assertThat(after.status()).isIn(AuctionStatus.ACTIVE,AuctionStatus.COMPLETED);
        assertThat(count("auction_sale")).isEqualTo(after.status()==AuctionStatus.COMPLETED?1:0);
    }
    @Test void failedServerProcessingRollsBackOwnershipAndExemptsUnpaidWinner() {
        var a=won(buyer);
        dsl.execute("create function reject_payment_order() returns trigger language plpgsql as $$ begin raise exception 'test server processing failure'; end $$");
        dsl.execute("create trigger reject_payment_order before insert on app_order for each row execute function reject_payment_order()");
        var commands=new AuctionPaymentCommands(service,dsl,manager);
        assertThatThrownBy(()->commands.pay(buyer,UUID.randomUUID(),a.id(),null)).isInstanceOf(RuntimeException.class);
        assertThat(count("auction_sale")).isZero();assertThat(dsl.fetchCount(APP_ORDER)).isOne();assertThat(count("auction_payment_incident")).isOne();
        expire(a.id()); service=service();service.finishNextDue();
        assertThat(service.eligibility(buyer).unpaidWins()).isZero();assertThat(count("auction_violation")).isZero();
    }
    @Test void bannedUsersMayPayExistingObligationsAndTemporaryBanDoesNotAffectOrdinaryCheckout() {
        var a=won(buyer);dsl.update(APP_USER).set(APP_USER.ACCOUNT_STATUS,"BANNED").where(APP_USER.ID.eq(buyer)).execute();
        assertThat(pay(buyer,a.id(),null).status()).isEqualTo(AuctionStatus.COMPLETED);
    }
    @Test void simultaneousExpiryOfDifferentAuctionsCountsEachOnceAndCreatesOnlyOneRestriction() throws Exception {
        var ids=new ArrayList<UUID>();
        for(int i=0;i<4;i++) {
            UUID t=newTicket(new BigDecimal("500"));var a=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(t,300L));
            bid(buyer,a.id(),"450");past(a.id(),dbNow().minusMinutes(65));ids.add(a.id());
        }
        var results=race(()->service.get(ids.get(0),buyer),()->service.get(ids.get(1),buyer),()->service.get(ids.get(2),buyer),()->service.get(ids.get(3),buyer));
        assertThat(results).allMatch(AuctionResponse.class::isInstance);
        assertThat(service.eligibility(buyer).unpaidWins()).isEqualTo(4);
        assertThat(count("auction_violation")).isEqualTo(4);assertThat(count("auction_restriction")).isOne();
        for(UUID id:ids)service.get(id,buyer);
        assertThat(count("auction_violation")).isEqualTo(4);assertThat(count("auction_restriction")).isOne();
        assertThat(service().eligibility(buyer).restrictedUntil()).isNotNull();
    }
    @Test void restrictedAutomaticBidderIsSkippedAndExistingWinCanStillBePaid() {
        var win=won(buyer); UUID t=newTicket(new BigDecimal("500"));
        var a=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(t,300L));
        service.setAutoBid(buyer,UUID.randomUUID(),a.id(),new SetAutoBidRequest(new BigDecimal("600")));
        dsl.execute("insert into auction_restriction(id,user_id,started_at,ends_at,reason) values(?,?,?,?,?)",UUID.randomUUID(),buyer,dbNow(),dbNow().plusDays(7),"UNPAID_WINS_THRESHOLD");
        bid(other,a.id(),"460");
        assertThat(service.get(a.id(),other).leading()).isTrue();assertThat(service.get(a.id(),other).currentPrice()).isEqualByComparingTo("460");
        assertThat(pay(buyer,win.id(),null).status()).isEqualTo(AuctionStatus.COMPLETED);
        assertThat(service.eligibility(buyer).restrictedUntil()).isNotNull();
    }
    @Test void temporaryAuctionBanAllowsOrdinaryCheckoutAndDoesNotChangeGlobalAccountStatus() {
        UUID seat=UUID.randomUUID();
        dsl.insertInto(SEAT).set(SEAT.ID,seat).set(SEAT.HALL_ID,hall).set(SEAT.ROW_NUMBER,9).set(SEAT.SEAT_NUMBER,9).execute();
        dsl.execute("insert into offer_seat(offer_id,seat_id) values(?,?)",offer,seat);
        dsl.execute("insert into auction_restriction(id,user_id,started_at,ends_at,reason) values(?,?,?,?,?)",UUID.randomUUID(),buyer,dbNow(),dbNow().plusDays(7),"UNPAID_WINS_THRESHOLD");
        var checkout=proxy(new OrderService(new OrderRepository(dsl),new cz.fit.cvut.seatlock.repository.UserRepository(dsl),new cz.fit.cvut.seatlock.repository.TicketRepository(dsl),new cz.fit.cvut.seatlock.repository.OfferRepository(dsl),new cz.fit.cvut.seatlock.repository.SeatRepository(dsl),new cz.fit.cvut.seatlock.repository.ActivityRepository(dsl)),OrderService.class);
        assertThat(checkout.checkout(buyer,activity,List.of(seat))).isNotNull();
        assertThat(dsl.selectFrom(APP_USER).where(APP_USER.ID.eq(buyer)).fetchSingle().getAccountStatus()).isEqualTo("ACTIVE");
    }
    @Test void failureAfterTicketTransferRollsBackEveryWriteAndNeverCreatesExtraOwnership() {
        var a=won(buyer);
        dsl.execute("create function reject_sale() returns trigger language plpgsql as $$ begin raise exception 'test receipt failure'; end $$");
        dsl.execute("create trigger reject_sale before insert on auction_sale for each row execute function reject_sale()");
        assertThatThrownBy(()->new AuctionPaymentCommands(service,dsl,manager).pay(buyer,UUID.randomUUID(),a.id(),null)).isInstanceOf(RuntimeException.class);
        assertThat(dsl.selectFrom(TICKET).where(TICKET.ID.eq(ticket)).fetchSingle().getOrderId()).isEqualTo(order);
        assertThat(service.get(a.id(),buyer).status()).isEqualTo(AuctionStatus.AWAITING_PAYMENT);
        assertThat(count("auction_sale")).isZero();assertThat(count("order_ticket_history")).isZero();assertThat(dsl.fetchCount(APP_ORDER)).isOne();
        assertThat(count("auction_payment_incident")).isOne();
    }
    @Test void businessErrorsCannotCreateSystemFailureExemptionsAndIdempotencyKeysCannotCrossCommands() {
        var a=won(buyer);var commands=new AuctionPaymentCommands(service,dsl,manager);
        assertCode(()->commands.pay(other,UUID.randomUUID(),a.id(),null),"AUCTION_NOT_FOUND");
        assertThat(count("auction_payment_incident")).isZero();
        UUID key=UUID.randomUUID();service.pay(buyer,key,a.id(),null);
        assertCode(()->service.reserveBuyNow(buyer,key,a.id()),"IDEMPOTENCY_CONFLICT");
        assertThat(count("auction_sale")).isOne();
    }
    @Test void waitingForTicketLockCannotExtendTheWinPaymentDeadline() throws Exception {
        var a=won(buyer);
        dsl.update(AUCTION).set(AUCTION.PAYMENT_DEADLINE,dbNow().plusNanos(300_000_000)).where(AUCTION.ID.eq(a.id())).execute();
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();var locked=new java.util.concurrent.CountDownLatch(1);
        try {
            var blocker=executor.submit(()->new TransactionTemplate(manager).execute(status->{
                dsl.selectFrom(TICKET).where(TICKET.ID.eq(ticket)).forUpdate().fetchSingle();locked.countDown();
                try{Thread.sleep(700);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new RuntimeException(e);}return null;
            }));
            assertThat(locked.await(3,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertCode(()->pay(buyer,a.id(),null),"PAYMENT_EXPIRED");blocker.get(3,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(count("auction_sale")).isZero();assertThat(count("auction_violation")).isOne();
        } finally {executor.shutdownNow();}
    }
    @Test void confirmedServerFailureThatCrossesDeadlineStillExemptsTheWin() {
        var a=won(buyer);
        dsl.update(AUCTION).set(AUCTION.PAYMENT_DEADLINE,dbNow().plusNanos(400_000_000)).where(AUCTION.ID.eq(a.id())).execute();
        dsl.execute("create function slow_reject_payment() returns trigger language plpgsql as $$ begin perform pg_sleep(0.7);raise exception 'confirmed server failure';end $$");
        dsl.execute("create trigger slow_reject_payment before insert on app_order for each row execute function slow_reject_payment()");
        assertThatThrownBy(()->new AuctionPaymentCommands(service,dsl,manager).pay(buyer,UUID.randomUUID(),a.id(),null)).isInstanceOf(RuntimeException.class);
        assertThat(count("auction_payment_incident")).isOne();service.finishNextDue();
        assertThat(service.eligibility(buyer).unpaidWins()).isZero();assertThat(count("auction_violation")).isZero();
    }
    @Test void failedBuyNowNeverExemptsASubsequentOrdinaryUnpaidWin() {
        var a=create(1800);bid(buyer,a.id(),"450");var r=reserve(buyer,a.id());
        dsl.execute("create function reject_buy_now() returns trigger language plpgsql as $$ begin raise exception 'test buy now failure';end $$");
        dsl.execute("create trigger reject_buy_now before insert on app_order for each row execute function reject_buy_now()");
        assertThatThrownBy(()->new AuctionPaymentCommands(service,dsl,manager).pay(buyer,UUID.randomUUID(),a.id(),new AuctionPaymentRequest(r.buyNowReservationId()))).isInstanceOf(RuntimeException.class);
        assertThat(count("auction_payment_incident")).isZero();
        service.cancelBuyNow(buyer,UUID.randomUUID(),a.id(),new AuctionPaymentRequest(r.buyNowReservationId()));past(a.id(),dbNow().minusMinutes(65));
        service.get(a.id(),buyer);assertThat(service.eligibility(buyer).unpaidWins()).isOne();
    }
    @Test void confirmedIncidentCanReverseAnExpiryRaceBanWithoutDeletingAuditHistory() {
        var ids=new ArrayList<UUID>();
        for(int i=0;i<3;i++){var a=won(buyer);expire(a.id());service.get(a.id(),buyer);ids.add(a.id());}
        assertThat(service.eligibility(buyer).restrictedUntil()).isNotNull();
        new TransactionTemplate(manager).executeWithoutResult(status->{
            // Represents the server's after-rollback confirmation arriving after the expiry worker.
            dsl.select(APP_USER.ID).from(APP_USER).where(APP_USER.ID.eq(buyer)).forNoKeyUpdate().fetchSingle();
            dsl.execute("insert into auction_payment_incident(auction_id,buyer_id,confirmed_at,reason) values(?,?,?,'SYSTEM_PAYMENT_PROCESSING_FAILURE')",ids.getFirst(),buyer,dbNow());
            new AuctionPaymentLedger(dsl).reconcileRestriction(buyer,ids.getFirst(),dbNow(),3,7);
        });
        assertThat(service.eligibility(buyer).restrictedUntil()).isNull();assertThat(service.eligibility(buyer).unpaidWins()).isEqualTo(2);
        assertThat(count("auction_violation")).isEqualTo(3);assertThat(count("auction_restriction")).isOne();assertThat(count("auction_restriction_reversal")).isOne();
        var a=create(300);assertThat(bid(buyer,a.id(),"450")).isNotNull();
        assertThat(service.notifications(buyer,0,20).items()).anyMatch(n->n.type().equals("AUCTION_RESTRICTION_LIFTED"));
    }
    @Test void delayedRecoveryDoesNotCountOldObligationsAgainAfterARestrictionCycleEnded() {
        var a=create(300);bid(buyer,a.id(),"450");past(a.id(),dbNow().minusDays(3));
        dsl.execute("insert into auction_restriction(id,user_id,started_at,ends_at,reason) values(?,?,?,?,?)",UUID.randomUUID(),buyer,dbNow().minusDays(8),dbNow().minusDays(1),"UNPAID_WINS_THRESHOLD");
        service=service();service.finishNextDue();
        assertThat(count("auction_violation")).isOne();assertThat(service.eligibility(buyer).unpaidWins()).isZero();
        assertThat(service.eligibility(buyer).restrictedUntil()).isNull();assertThat(count("auction_restriction")).isOne();
    }
    @Test void serverProcessingFailureCanRetryTheSameCommandAfterServiceReconstruction() {
        var a=won(buyer);UUID key=UUID.randomUUID();
        dsl.execute("create function reject_first_pay() returns trigger language plpgsql as $$ begin raise exception 'test initial failure';end $$");
        dsl.execute("create trigger reject_first_pay before insert on app_order for each row execute function reject_first_pay()");
        assertThatThrownBy(()->new AuctionPaymentCommands(service,dsl,manager).pay(buyer,key,a.id(),null)).isInstanceOf(RuntimeException.class);
        dsl.execute("drop trigger reject_first_pay on app_order");service=service();
        var paid=new AuctionPaymentCommands(service,dsl,manager).pay(buyer,key,a.id(),null);
        assertThat(paid.status()).isEqualTo(AuctionStatus.COMPLETED);assertThat(count("auction_sale")).isOne();assertThat(dsl.fetchCount(APP_ORDER)).isEqualTo(2);
    }
    @Test void addressedNotificationsArePrivateAndReadIsIdempotent() {
        var a=won(buyer);var n=service.notifications(buyer,0,20).items().getFirst();
        assertCode(()->{service.readNotification(other,n.id());return null;},"AUCTION_NOT_FOUND");
        service.readNotification(buyer,n.id());service.readNotification(buyer,n.id());
        assertThat(service.notifications(buyer,0,20).items().getFirst().readAt()).isNotNull();
        assertThat(service.notifications(other,0,20).items()).isEmpty();
    }
}

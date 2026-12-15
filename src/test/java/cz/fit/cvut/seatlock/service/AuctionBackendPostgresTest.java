package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.enums.AuctionStatus;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.*;
import cz.fit.cvut.seatlock.repository.*;
import liquibase.*;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;

/** Uses only the expendable PostgreSQL on port 55439, never application configuration. */
@EnabledIfEnvironmentVariable(named = "SEATLOCK_AUCTION_POSTGRES_TESTS", matches = "true")
class AuctionBackendPostgresTest extends AuctionPostgresFixture {
    @Test void createsExactServerPricesAndSnapshotsCannotBeRepricedOrTakenFromCurrentOffer() {
        dsl.update(OFFER).set(OFFER.PRICE, new BigDecimal("9999.99")).where(OFFER.ID.eq(offer)).execute();
        var auction = create(3600);
        assertThat(auction.originalPrice()).isEqualByComparingTo("500");
        assertThat(auction.startingPrice()).isEqualByComparingTo("450");
        assertThat(auction.minimumIncrement()).isEqualByComparingTo("5");
        assertThat(auction.maximumPrice()).isEqualByComparingTo("750");
        assertThat(auction.buyNowPrice()).isEqualByComparingTo("875");
        assertThat(auction.buyNowSellerPayout()).isEqualByComparingTo("750");
        assertThat(auction.buyNowPlatformCommission()).isEqualByComparingTo("125");
        assertThat(auction.buyNowSellerPayout().add(auction.buyNowPlatformCommission())).isEqualByComparingTo(auction.buyNowPrice());
        assertThatThrownBy(() -> dsl.update(TICKET).set(TICKET.PURCHASE_PRICE, BigDecimal.TEN).where(TICKET.ID.eq(ticket)).execute())
                .hasMessageContaining("immutable");
    }

    @ParameterizedTest @ValueSource(ints = {48, 28, 20, 12, 6, 4})
    void appliesTwentyFourHourAndFourHourDurationLimits(int hours) {
        LocalDateTime event = dbNow().plusHours(hours).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Europe/Prague")).toLocalDateTime();
        eventTime(event);
        long max = Math.min(24, hours - 4) * 3600L;
        if (max == 0) {
            assertCode(() -> create(1), "EVENT_TOO_CLOSE"); return;
        }
        if (max < 86400) assertCode(() -> create(max + 1), "INVALID_REQUEST");
        // Leave wall-clock margin under concurrent Docker builds; exact inclusivity has deterministic AuctionTimingTest coverage.
        assertThat(create(hours > 28 ? max : max - 30).status()).isEqualTo(AuctionStatus.ACTIVE);
    }

    @Test void rejectsInvalidDurationMissingHistoryOwnershipStatusesCancellationAndUserRestrictions() {
        assertCode(() -> create(0), "INVALID_REQUEST");
        assertCode(() -> create(-1), "INVALID_REQUEST");
        assertCode(() -> create(86401), "INVALID_REQUEST");
        assertCode(() -> service.create(buyer, UUID.randomUUID(), new CreateAuctionRequest(ticket, 300L)), "AUCTION_NOT_FOUND");
        dsl.update(APP_ORDER).set(APP_ORDER.STATUS, "PENDING").where(APP_ORDER.ID.eq(order)).execute();
        assertCode(() -> create(300), "TICKET_NOT_ELIGIBLE");
        dsl.update(APP_ORDER).set(APP_ORDER.STATUS, "PAID").where(APP_ORDER.ID.eq(order)).execute();
        dsl.update(TICKET).set(TICKET.STATUS, "USED").where(TICKET.ID.eq(ticket)).execute();
        assertCode(() -> create(300), "TICKET_NOT_ELIGIBLE");
        dsl.update(TICKET).set(TICKET.STATUS, "SOLD").where(TICKET.ID.eq(ticket)).execute();
        dsl.update(ACTIVITY).set(ACTIVITY.CANCELLED_AT, dbNow()).where(ACTIVITY.ID.eq(activity)).execute();
        assertCode(() -> create(300), "EVENT_CANCELLED");
        dsl.update(ACTIVITY).setNull(ACTIVITY.CANCELLED_AT).where(ACTIVITY.ID.eq(activity)).execute();
        dsl.update(APP_USER).set(APP_USER.ACCOUNT_STATUS, "BANNED").where(APP_USER.ID.eq(seller)).execute();
        assertThatThrownBy(() -> create(300)).isInstanceOf(AccountBannedException.class);
        dsl.update(APP_USER).set(APP_USER.ACCOUNT_STATUS, "ACTIVE").set(APP_USER.RESTRICTION_VERSION, 1L).where(APP_USER.ID.eq(seller)).execute();
        assertThatThrownBy(() -> create(300)).isInstanceOf(RestrictionSyncPendingException.class);
        UUID legacy = newTicket(null);
        dsl.update(APP_USER).set(APP_USER.RESTRICTION_SYNCED_VERSION, 1L).where(APP_USER.ID.eq(seller)).execute();
        assertCode(() -> service.create(seller, UUID.randomUUID(), new CreateAuctionRequest(legacy, 300L)), "ORIGINAL_PRICE_UNAVAILABLE");
    }

    @Test void bidsAreBindingExactAndLimitedAndMaximumClosesImmediatelyWithOneHourPayment() {
        var a = create(3600);
        assertCode(() -> bid(seller, a.id(), "450"), "SELF_BID_FORBIDDEN");
        assertCode(() -> bid(buyer, a.id(), "449.99"), "BID_OUT_OF_RANGE");
        var first = bid(buyer, a.id(), "450");
        assertCode(() -> bid(other, a.id(), "454.99"), "BID_OUT_OF_RANGE");
        bid(other, a.id(), "455.1234567890123456789");
        assertCode(() -> bid(buyer, a.id(), "750.001"), "BID_OUT_OF_RANGE");
        var last = bid(buyer, a.id(), "750");
        var closed = service.get(a.id(), buyer);
        assertThat(closed.status()).isEqualTo(AuctionStatus.AWAITING_PAYMENT);
        assertThat(closed.winner()).isTrue();
        assertThat(closed.completedAt()).isEqualTo(last.placedAt());
        assertThat(Duration.between(closed.completedAt(), closed.paymentDeadline())).isEqualTo(Duration.ofHours(1));
        assertThat(service.history(a.id(), buyer, 0, 100).items()).hasSize(3).first().isEqualTo(first);
        assertCode(() -> bid(other, a.id(), "750"), "AUCTION_CLOSED");
        assertCode(() -> service.cancel(seller, UUID.randomUUID(), a.id()), "CANCELLATION_FORBIDDEN");
        assertThat(dsl.select(APP_ORDER.USER_ID).from(APP_ORDER).where(APP_ORDER.ID.eq(order)).fetchSingle(APP_ORDER.USER_ID)).isEqualTo(seller);
    }

    @Test void cancelledAuctionReleasesTicketAndBidsPreventCancellation() {
        var a = create(300); var key = UUID.randomUUID();
        assertCode(() -> service.cancel(buyer, UUID.randomUUID(), a.id()), "AUCTION_NOT_FOUND");
        var cancelled = service.cancel(seller, key, a.id());
        assertThat(cancelled.status()).isEqualTo(AuctionStatus.CANCELLED);
        assertThat(service.cancel(seller, key, a.id()).id()).isEqualTo(a.id());
        var next = create(300); bid(buyer, next.id(), "450");
        assertCode(() -> service.cancel(seller, UUID.randomUUID(), next.id()), "CANCELLATION_FORBIDDEN");
    }

    @Test void persistsIdempotencyAcrossNewServiceInstancesAndRejectsChangedPayload() {
        UUID key = UUID.randomUUID(); var request = new CreateAuctionRequest(ticket, 300L);
        var a = service.create(seller, key, request);
        assertThat(service().create(seller, key, request).id()).isEqualTo(a.id());
        assertCode(() -> service.create(seller, key, new CreateAuctionRequest(ticket, 301L)), "IDEMPOTENCY_CONFLICT");
        UUID bidKey = UUID.randomUUID(); var bid = new PlaceAuctionBidRequest(new BigDecimal("450.00"));
        var first = service.bid(buyer, bidKey, a.id(), bid);
        assertThat(service().bid(buyer, bidKey, a.id(), new PlaceAuctionBidRequest(new BigDecimal("450")))).isEqualTo(first);
        assertCode(() -> service.bid(buyer, bidKey, a.id(), new PlaceAuctionBidRequest(new BigDecimal("455"))), "IDEMPOTENCY_CONFLICT");
        assertThat(dsl.fetchCount(AUCTION)).isOne(); assertThat(dsl.fetchCount(AUCTION_BID)).isOne();
    }

    @Test void schedulerRecoversAfterRestartUsingDeadlineFromEndsAtAndExpiresUnpaidWinner() {
        var a = create(300); bid(buyer, a.id(), "450");
        LocalDateTime end = dbNow().minusMinutes(90);
        past(a.id(), end);
        var restarted = service(); assertThat(restarted.finishNextDue()).isTrue();
        var closed = restarted.get(a.id(), buyer);
        assertThat(closed.status()).isEqualTo(AuctionStatus.PAYMENT_EXPIRED);
        assertThat(closed.completedAt()).isEqualTo(end.toInstant(ZoneOffset.UTC));
        assertThat(closed.paymentDeadline()).isEqualTo(end.plusHours(1).toInstant(ZoneOffset.UTC));
        assertThat(closed.winner()).isTrue();
        assertThat(restarted.finishNextDue()).isFalse();
        assertThat(create(300).status()).isEqualTo(AuctionStatus.ACTIVE);
    }

    @Test void plannedFinishDoesNotExtendPaymentTimeAndNoBidsLeaveTicketWithSeller() {
        var a = create(300); bid(buyer, a.id(), "450"); LocalDateTime end = dbNow().minusMinutes(10); past(a.id(), end);
        service.finishNextDue(); var closed = service.get(a.id(), buyer);
        assertThat(closed.status()).isEqualTo(AuctionStatus.AWAITING_PAYMENT);
        assertThat(closed.paymentDeadline()).isEqualTo(end.plusHours(1).toInstant(ZoneOffset.UTC));
        assertCode(() -> create(300), "TICKET_ON_AUCTION");
        dsl.update(AUCTION).set(AUCTION.PAYMENT_DEADLINE, dbNow()).where(AUCTION.ID.eq(a.id())).execute();
        service.finishNextDue(); assertThat(service.get(a.id(), buyer).status()).isEqualTo(AuctionStatus.PAYMENT_EXPIRED);
        var empty = create(300); past(empty.id(), dbNow().minusSeconds(1)); service.finishNextDue();
        assertThat(service.get(empty.id(), null).status()).isEqualTo(AuctionStatus.EXPIRED);
        assertThat(dsl.select(TICKET.ORDER_ID).from(TICKET).where(TICKET.ID.eq(ticket)).fetchSingle(TICKET.ORDER_ID)).isEqualTo(order);
    }

    @Test void expiryCommitsEvenWhenLateBidReturnsAConflict() {
        var a = create(300); past(a.id(), dbNow().minusSeconds(1));
        assertCode(() -> bid(buyer, a.id(), "450"), "AUCTION_CLOSED");
        assertThat(new AuctionRepository(dsl).findById(a.id()).orElseThrow().getStatus()).isEqualTo(AuctionStatus.EXPIRED);
        assertThat(dsl.fetchCount(AUCTION_BID)).isZero();
    }

    @Test void listSearchesAllRowsAndScopesByActualActorAndPaginatesHistory() {
        var a = create(300); bid(buyer, a.id(), "450");
        assertThat(service.list(buyer, "participating", null, null, "EVENT", "endsAt", 0, 1).total()).isOne();
        assertThat(service.list(other, "participating", null, null, "", "endsAt", 0, 1).total()).isZero();
        assertThat(service.list(seller, "mine", null, activity, "", "priceDesc", 0, 1).items()).hasSize(1);
        assertThat(service.list(buyer, "mine", null, null, "", "createdAt", 0, 1).items()).isEmpty();
        assertThat(service.list(null, "all", AuctionStatus.ACTIVE, null, "missing", "priceAsc", 0, 1).total()).isZero();
        assertThat(service.history(a.id(), other, 1, 1).items()).isEmpty();
        assertCode(() -> service.list(buyer, "mine", null, null, "", "id;drop", 0, 1), "INVALID_REQUEST");
        assertCode(() -> service.history(a.id(), buyer, -1, 20), "INVALID_REQUEST");
        assertCode(() -> service.history(a.id(), buyer, 0, 101), "INVALID_REQUEST");
    }

    @Test void simultaneousBidsSerializeAgainstUpdatedLeadingPrice() throws Exception {
        var a = create(300);
        var results = race(() -> bid(buyer, a.id(), "450"), () -> bid(other, a.id(), "450"));
        assertThat(results.stream().filter(AuctionBidResponse.class::isInstance)).hasSize(1);
        assertThat(results.stream().filter(AuctionException.class::isInstance)).hasSize(1);
        assertThat(dsl.fetchCount(AUCTION_BID)).isOne();
        assertThat(service.get(a.id(), null).currentPrice()).isEqualByComparingTo("450");
    }

    @Test void cancellationAndFirstBidHaveExactlyOneWinner() throws Exception {
        var a = create(300);
        var results = race(() -> service.cancel(seller, UUID.randomUUID(), a.id()), () -> bid(buyer, a.id(), "450"));
        assertThat(results.stream().filter(AuctionException.class::isInstance)).hasSize(1);
        var status = service.get(a.id(), null).status();
        assertThat(status).isIn(AuctionStatus.ACTIVE, AuctionStatus.CANCELLED);
        assertThat(dsl.fetchCount(AUCTION_BID)).isEqualTo(status == AuctionStatus.ACTIVE ? 1 : 0);
    }

    @Test void simultaneousDuplicateRequestsOnlyInsertOnce() throws Exception {
        var key = UUID.randomUUID();
        var created = race(() -> service.create(seller, key, new CreateAuctionRequest(ticket, 300L)),
                () -> service().create(seller, key, new CreateAuctionRequest(ticket, 300L)));
        assertThat(created).allMatch(AuctionResponse.class::isInstance);
        assertThat(((AuctionResponse) created.get(0)).id()).isEqualTo(((AuctionResponse) created.get(1)).id());
        UUID id = ((AuctionResponse) created.get(0)).id(); UUID bidKey = UUID.randomUUID();
        var placed = race(() -> service.bid(buyer, bidKey, id, new PlaceAuctionBidRequest(new BigDecimal("450"))),
                () -> service().bid(buyer, bidKey, id, new PlaceAuctionBidRequest(new BigDecimal("450.0"))));
        assertThat(placed).allMatch(AuctionBidResponse.class::isInstance);
        assertThat(dsl.fetchCount(AUCTION_BID)).isOne();
    }

    @Test void multipleClosingProcessesAndLateBidCannotChangeAnExpiredAuction() throws Exception {
        var a = create(300); bid(buyer, a.id(), "450"); past(a.id(), dbNow().minusSeconds(1));
        var results = race(() -> service.finishNextDue(), () -> service().finishNextDue(), () -> bid(other, a.id(), "455"));
        assertThat(results).noneMatch(v -> v instanceof AuctionBidResponse);
        assertThat(service.get(a.id(), buyer).status()).isEqualTo(AuctionStatus.AWAITING_PAYMENT);
        assertThat(dsl.fetchCount(AUCTION_BID)).isOne();
    }

    @Test void waitsForAuctionLockThenChecksRealClockInsteadOfTransactionStart() throws Exception {
        var a = create(1); ExecutorService executor = Executors.newSingleThreadExecutor();
        try (var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            connection.createStatement().execute("SELECT id FROM auction WHERE id='" + a.id() + "' FOR UPDATE");
            var future = executor.submit(() -> capture(() -> bid(buyer, a.id(), "450")));
            // Wait until the request is actually blocked on the PostgreSQL row lock.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline && dsl.fetchCount(DSL.table("pg_stat_activity"), DSL.field("wait_event_type").eq("Lock")) == 0) Thread.onSpinWait();
            connection.createStatement().execute("SELECT pg_sleep(1.05)"); connection.commit();
            assertThat(future.get(10, TimeUnit.SECONDS)).isInstanceOf(AuctionException.class);
            assertThat(dsl.fetchCount(AUCTION_BID)).isZero();
        } finally { executor.shutdownNow(); }
    }

    @Test void utcPersistencePreservesRealHoursAcrossPragueDaylightSavingTransitions() {
        for (LocalDate day : List.of(LocalDate.of(2027, 3, 28), LocalDate.of(2027, 10, 31))) {
            Instant won = day.atTime(1, 30).atZone(ZoneId.of("Europe/Prague")).toInstant();
            assertThat(Duration.between(won, LocalDateTime.ofInstant(won, ZoneOffset.UTC).plusHours(1).toInstant(ZoneOffset.UTC)))
                    .isEqualTo(Duration.ofHours(1));
        }
        var a = create(300); bid(buyer, a.id(), "450");
        LocalDateTime end = LocalDateTime.of(2026, 10, 25, 0, 30);
        past(a.id(), end); service.finishNextDue(); var expired = service.get(a.id(), buyer);
        assertThat(Duration.between(expired.completedAt(), expired.paymentDeadline())).isEqualTo(Duration.ofHours(1));
        assertThat(expired.completedAt()).isEqualTo(Instant.parse("2026-10-25T00:30:00Z"));
    }

    @Test void checkoutSnapshotsExactIndividualPricesAndTotalAndPreservesLegacyResponseShape() {
        dsl.update(OFFER).set(OFFER.PRICE, new BigDecimal("123.456789012345")).where(OFFER.ID.eq(offer)).execute();
        UUID seat = UUID.randomUUID();
        dsl.insertInto(SEAT).set(SEAT.ID, seat).set(SEAT.HALL_ID, hall).set(SEAT.ROW_NUMBER, 9).set(SEAT.SEAT_NUMBER, 9).execute();
        dsl.insertInto(DSL.table("offer_seat")).columns(DSL.field("offer_id", UUID.class), DSL.field("seat_id", UUID.class)).values(offer, seat).execute();
        var checkout = new OrderService(new OrderRepository(dsl), new UserRepository(dsl), new TicketRepository(dsl),
                new OfferRepository(dsl), new SeatRepository(dsl), new ActivityRepository(dsl));
        new TransactionTemplate(manager).execute(s -> checkout.checkout(buyer, activity, List.of(seat)));
        var bought = dsl.selectFrom(TICKET).where(TICKET.SEAT_ID.eq(seat)).fetchSingle();
        assertThat(bought.getPurchasePrice()).isEqualByComparingTo("123.456789012345");
        assertThat(dsl.select(APP_ORDER.TOTAL_PRICE).from(APP_ORDER).where(APP_ORDER.ID.eq(bought.getOrderId())).fetchSingle(APP_ORDER.TOTAL_PRICE)).isEqualByComparingTo(bought.getPurchasePrice());
        dsl.update(OFFER).set(OFFER.PRICE, BigDecimal.ONE).where(OFFER.ID.eq(offer)).execute();
        var auction = service.create(buyer, UUID.randomUUID(), new CreateAuctionRequest(bought.getId(), 300L));
        assertThat(auction.originalPrice()).isEqualByComparingTo("123.456789012345");
        assertThat(auction.minimumIncrement()).isEqualByComparingTo("1.23456789012345");
    }

    @Test void upgradesExistingFractionalFloatValuesWithoutInventingTicketHistoryAndReapplies() throws Exception {
        int rollbackSteps = dsl.fetchSingle("select count(*) from databasechangelog where orderexecuted >= (select orderexecuted from databasechangelog where id='04-auction-purchase-history')").get(0,Integer.class);
        try (var connection = source.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            try (var migration = new Liquibase("db/changelog/changelog-master.xml", new ClassLoaderResourceAccessor(), database)) {
                migration.rollback(rollbackSteps, new Contexts(), new LabelExpression());
            }
        }
        dsl.execute("UPDATE offer SET price = 0.12345678901234567 WHERE id = ?", offer);
        dsl.execute("UPDATE app_order SET total_price = 19.95 WHERE id = ?", order);
        String originalOffer = dsl.fetchSingle("SELECT price::text FROM offer WHERE id = ?", offer).get(0, String.class);
        String originalTotal = dsl.fetchSingle("SELECT total_price::text FROM app_order WHERE id = ?", order).get(0, String.class);
        for (int pass = 0; pass < 2; pass++) try (var connection = source.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            try (var migration = new Liquibase("db/changelog/changelog-master.xml", new ClassLoaderResourceAccessor(), database)) {
                migration.update(new Contexts(), new LabelExpression());
            }
        }
        assertThat(dsl.select(OFFER.PRICE).from(OFFER).where(OFFER.ID.eq(offer)).fetchSingle(OFFER.PRICE)).isEqualByComparingTo(originalOffer);
        assertThat(dsl.select(APP_ORDER.TOTAL_PRICE).from(APP_ORDER).where(APP_ORDER.ID.eq(order)).fetchSingle(APP_ORDER.TOTAL_PRICE)).isEqualByComparingTo(originalTotal);
        assertThat(dsl.select(TICKET.PURCHASE_PRICE).from(TICKET).where(TICKET.ID.eq(ticket)).fetchSingle(TICKET.PURCHASE_PRICE)).isNull();
        assertCode(() -> create(300), "ORIGINAL_PRICE_UNAVAILABLE");
    }

    @Test void readProjectionAndStatusFilterUseTheDeadlineEvenBeforeWorkerRuns() {
        var a = create(300); bid(buyer, a.id(), "450"); past(a.id(), dbNow().minusMinutes(90));
        assertThat(service.list(null, "all", AuctionStatus.ACTIVE, null, "", "endsAt", 0, 20).total()).isZero();
        var expired = service.list(null, "all", AuctionStatus.PAYMENT_EXPIRED, null, "", "endsAt", 0, 20);
        assertThat(expired.total()).isOne(); assertThat(expired.items().getFirst().status()).isEqualTo(AuctionStatus.PAYMENT_EXPIRED);
        assertThat(new AuctionRepository(dsl).findById(a.id()).orElseThrow().getStatus()).isEqualTo(AuctionStatus.ACTIVE);
        service.finishNextDue();
        assertThat(new AuctionRepository(dsl).findById(a.id()).orElseThrow().getStatus()).isEqualTo(AuctionStatus.PAYMENT_EXPIRED);
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.transaction.annotation.EnableTransactionManagement
    @org.springframework.context.annotation.Import({AuctionService.class, AuctionRepository.class, AuctionBidRepository.class, AutoBidRepository.class,
            OrderService.class, OrderRepository.class, UserRepository.class, TicketRepository.class, OfferRepository.class,
            SeatRepository.class, ActivityRepository.class, AuctionClosingJob.class, AuctionPaymentCommands.class})
    static class Wiring {}

    @Test void springWiredCheckoutWithDifferentPricesResaleBidsTimeoutAndRelisting() {
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.registerBean(DSLContext.class, () -> dsl);
            context.registerBean(org.springframework.transaction.PlatformTransactionManager.class, () -> manager);
            context.register(Wiring.class); context.refresh();
            var checkout = context.getBean(OrderService.class); var trading = context.getBean(AuctionService.class);
            var job = context.getBean(AuctionClosingJob.class);
            UUID cheapOffer = UUID.randomUUID(); UUID firstSeat = UUID.randomUUID(), secondSeat = UUID.randomUUID();
            dsl.insertInto(OFFER).set(OFFER.ID, cheapOffer).set(OFFER.ACTIVITY_ID, activity).set(OFFER.TYPE, "VIP").set(OFFER.PRICE, new BigDecimal("123.45")).execute();
            for (UUID seat : List.of(firstSeat, secondSeat)) dsl.insertInto(SEAT).set(SEAT.ID, seat).set(SEAT.HALL_ID, hall).set(SEAT.ROW_NUMBER, 10)
                    .set(SEAT.SEAT_NUMBER, seat.equals(firstSeat) ? 1 : 2).execute();
            for (var entry : Map.of(firstSeat, offer, secondSeat, cheapOffer).entrySet()) dsl.insertInto(DSL.table("offer_seat"))
                    .columns(DSL.field("offer_id", UUID.class), DSL.field("seat_id", UUID.class)).values(entry.getValue(), entry.getKey()).execute();
            checkout.checkout(buyer, activity, List.of(firstSeat, secondSeat));
            var first = dsl.selectFrom(TICKET).where(TICKET.SEAT_ID.eq(firstSeat)).fetchSingle();
            var second = dsl.selectFrom(TICKET).where(TICKET.SEAT_ID.eq(secondSeat)).fetchSingle();
            assertThat(first.getPurchasePrice()).isEqualByComparingTo("500");
            assertThat(second.getPurchasePrice()).isEqualByComparingTo("123.45");
            assertThat(dsl.select(APP_ORDER.TOTAL_PRICE).from(APP_ORDER).where(APP_ORDER.ID.eq(first.getOrderId())).fetchSingle(APP_ORDER.TOTAL_PRICE))
                    .isEqualByComparingTo("623.45");
            assertThat(checkout.getOrderByIdForUser(first.getOrderId(), buyer).totalPrice()).isEqualTo(623.45);
            dsl.update(OFFER).set(OFFER.PRICE, new BigDecimal("9999.99")).where(OFFER.ID.in(offer, cheapOffer)).execute();
            var auction = trading.create(buyer, UUID.randomUUID(), new CreateAuctionRequest(first.getId(), 300L));
            var cheap = trading.create(buyer, UUID.randomUUID(), new CreateAuctionRequest(second.getId(), 300L));
            assertThat(cheap.originalPrice()).isEqualByComparingTo("123.45");
            assertThat(auction.startingPrice()).isEqualByComparingTo("450"); assertThat(auction.minimumIncrement()).isEqualByComparingTo("5");
            assertThat(auction.maximumPrice()).isEqualByComparingTo("750"); assertThat(auction.buyNowPrice()).isEqualByComparingTo("875");
            assertThat(auction.buyNowSellerPayout()).isEqualByComparingTo("750"); assertThat(auction.buyNowPlatformCommission()).isEqualByComparingTo("125");
            trading.bid(other, UUID.randomUUID(), auction.id(), new PlaceAuctionBidRequest(new BigDecimal("450")));
            var win = trading.bid(seller, UUID.randomUUID(), auction.id(), new PlaceAuctionBidRequest(new BigDecimal("750")));
            assertThat(trading.get(auction.id(), seller).status()).isEqualTo(AuctionStatus.AWAITING_PAYMENT);
            assertThat(trading.get(auction.id(), seller).paymentDeadline()).isEqualTo(win.placedAt().plusSeconds(3600));
            dsl.update(AUCTION).set(AUCTION.CREATED_AT, dbNow().minusHours(2)).set(AUCTION.PAYMENT_DEADLINE, dbNow()).where(AUCTION.ID.eq(auction.id())).execute();
            job.closeDue();
            assertThat(trading.get(auction.id(), seller).status()).isEqualTo(AuctionStatus.PAYMENT_EXPIRED);
            assertThat(dsl.select(APP_ORDER.USER_ID).from(APP_ORDER).where(APP_ORDER.ID.eq(first.getOrderId())).fetchSingle(APP_ORDER.USER_ID)).isEqualTo(buyer);
            assertThat(trading.create(buyer, UUID.randomUUID(), new CreateAuctionRequest(first.getId(), 300L)).status()).isEqualTo(AuctionStatus.ACTIVE);
        }
    }

    @Test void ownerTicketPickerReturnsExactPricesEligibilityAndNoOtherUsersTickets() {
        var mine = service.myTickets(seller, 0, 20);
        assertThat(mine.total()).isOne(); var own = mine.items().getFirst();
        assertThat(own.ticketId()).isEqualTo(ticket); assertThat(own.eligible()).isTrue();
        assertThat(own.startingPrice()).isEqualByComparingTo("450"); assertThat(own.maximumPrice()).isEqualByComparingTo("750");
        assertThat(own.maxDurationSeconds()).isEqualTo(86400); assertThat(own.rowNumber()).isEqualTo(1);
        assertThat(service.myTickets(buyer, 0, 20).total()).isZero();
        assertThat(service.myTickets(buyer, 0, 20, ticket).total()).isZero();
        assertCode(() -> service.myTickets(null, 0, 20), "UNAUTHORIZED");
        UUID legacy = newTicket(null);
        var old = service.myTickets(seller, 0, 20, legacy).items().getFirst();
        assertThat(old.eligible()).isFalse(); assertThat(old.ineligibilityReason()).isEqualTo("ORIGINAL_PRICE_UNAVAILABLE");
        assertThat(old.originalPrice()).isNull(); assertThat(old.startingPrice()).isNull();
        var auction = create(300);
        var listed = service.myTickets(seller, 0, 20, ticket).items().getFirst();
        assertThat(listed.ineligibilityReason()).isEqualTo("TICKET_ON_AUCTION"); assertThat(listed.auctionId()).isEqualTo(auction.id());
        dsl.update(APP_USER).set(APP_USER.ACCOUNT_STATUS, "BANNED").where(APP_USER.ID.eq(seller)).execute();
        assertThat(service.myTickets(seller, 0, 20, ticket).items().getFirst().ineligibilityReason()).isEqualTo("ACCOUNT_BANNED");
    }

    @Test void ownerTicketPickerKeepsExactPastSelectionVisibleAsIneligible() {
        eventTime(LocalDateTime.now(ZoneId.of("Europe/Prague")).minusDays(1));
        assertThat(service.myTickets(seller, 0, 20).total()).isZero();
        var selected = service.myTickets(seller, 0, 20, ticket).items().getFirst();
        assertThat(selected.eligible()).isFalse(); assertThat(selected.ineligibilityReason()).isEqualTo("EVENT_TOO_CLOSE");
        assertThat(selected.maxDurationSeconds()).isZero();
    }

    @Test void auctionResponsesExposePreciseStringsServerActionFlagsAndNextBidWithoutIdentities() {
        var auction = create(300);
        assertThat(auction.canCancel()).isTrue(); assertThat(auction.canBid()).isFalse();
        assertThat(auction.nextBidAmount()).isEqualByComparingTo("450"); assertThat(auction.hallName()).isEqualTo("Hall");
        assertThat(service.get(auction.id(), null).canBid()).isFalse();
        assertThat(service.get(auction.id(), buyer).canBid()).isTrue();
        var placed = bid(buyer, auction.id(), "450.1234567890123456789");
        var updated = service.get(auction.id(), buyer);
        assertThat(updated.nextBidAmount()).isEqualByComparingTo("455.1234567890123456789");
        assertThat(service.get(auction.id(), seller).canCancel()).isFalse();
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        assertThat(mapper.writeValueAsString(updated)).contains("\"currentPrice\":\"450.1234567890123456789\"", "\"nextBidAmount\":\"455.1234567890123456789\"")
                .doesNotContain("sellerId", "currentLeaderId", "@example.invalid");
        assertThat(mapper.writeValueAsString(placed)).contains("\"amount\":\"450.1234567890123456789\"");
        assertThat(mapper.writeValueAsString(service.myTickets(seller, 0, 20, ticket))).contains("\"originalPrice\":\"500\"");
        bid(other, auction.id(), "750"); assertThat(service.get(auction.id(), buyer).nextBidAmount()).isNull();
    }

    @Test void documentedNewEventWithoutPricesThenSetOffersCheckoutAndAuctionPathWorks() {
        var activityService = proxy(new ActivityService(new ActivityRepository(dsl), new ActivityCategoryRepository(dsl),
                new HallRepository(dsl), new PerformerRepository(dsl), new SeatRepository(dsl), new TicketRepository(dsl),
                new OfferRepository(dsl), event -> {}, org.mockito.Mockito.mock(cz.fit.cvut.seatlock.es_documents.ActivitySearchRepository.class)), ActivityService.class);
        var category = dsl.select(ACTIVITY.ACTIVITY_CATEGORY_ID).from(ACTIVITY).where(ACTIVITY.ID.eq(activity)).fetchSingle(ACTIVITY.ACTIVITY_CATEGORY_ID);
        LocalDate day = LocalDate.now(ZoneId.of("Europe/Prague")).plusDays(5);
        String name = "Manual API preparation " + UUID.randomUUID();
        assertThat(activityService.createActivity(new ActivityRequest(name, day, LocalTime.of(18, 0), LocalTime.of(20, 0),
                "Isolated manual-path fixture", category, hall, List.of(), List.of()))).isTrue();
        UUID event = new ActivityRepository(dsl).findByName(name).orElseThrow().getId();
        var withoutPrices = activityService.getSeatMap(event);
        assertThat(withoutPrices.priceZones()).isEmpty();
        var rows = withoutPrices.rows().stream().map(row -> new RowOfferInput(row.number(), "STANDARD")).toList();
        assertThat(activityService.setOffers(event, new SetOffersInput(List.of(new TicketTypeInput("STANDARD", new BigDecimal("500"))), rows))).isTrue();
        assertThat(activityService.getSeatMap(event).rows().getFirst().tickets().getFirst().price()).isEqualTo(500.0);
        UUID selectedSeat = withoutPrices.rows().getFirst().tickets().getFirst().id();
        var checkout = proxy(new OrderService(new OrderRepository(dsl), new UserRepository(dsl), new TicketRepository(dsl),
                new OfferRepository(dsl), new SeatRepository(dsl), new ActivityRepository(dsl)), OrderService.class);
        checkout.checkout(buyer, event, List.of(selectedSeat));
        var bought = dsl.select(TICKET.ID, TICKET.PURCHASE_PRICE).from(TICKET).join(OFFER).on(TICKET.OFFER_ID.eq(OFFER.ID))
                .where(OFFER.ACTIVITY_ID.eq(event)).fetchSingle();
        assertThat(bought.get(TICKET.PURCHASE_PRICE)).isEqualByComparingTo("500");
        var listing = service.create(buyer, UUID.randomUUID(), new CreateAuctionRequest(bought.get(TICKET.ID), 3600L));
        assertThat(listing.startingPrice()).isEqualByComparingTo("450"); assertThat(listing.buyNowPrice()).isEqualByComparingTo("875");
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
    @org.springframework.context.annotation.Import({Wiring.class, ActivityService.class, HallService.class,
            HallRepository.class, ActivityCategoryRepository.class, PerformerRepository.class,
            cz.fit.cvut.seatlock.graphql.ActivityResolver.class, cz.fit.cvut.seatlock.graphql.HallResolver.class,
            cz.fit.cvut.seatlock.graphql.OrderResolver.class, cz.fit.cvut.seatlock.graphql.GlobalGraphQLExceptionHandler.class,
            cz.fit.cvut.seatlock.security.AccountRestrictions.class, cz.fit.cvut.seatlock.config.GraphQlConfig.class})
    static class PricingWiring {
        @org.springframework.context.annotation.Bean
        static org.springframework.security.access.expression.method.MethodSecurityExpressionHandler methodSecurityExpressionHandler() {
            var handler = new org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler();
            handler.setRoleHierarchy(org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl.fromHierarchy(
                    "ROLE_ADMIN > ROLE_ORGANIZATION \n ROLE_ORGANIZATION > ROLE_CUSTOMER"));
            return handler;
        }
    }

    record PricingGraphQl(org.springframework.context.annotation.AnnotationConfigApplicationContext context,
            org.springframework.graphql.test.tester.GraphQlTester tester) implements AutoCloseable {
        @Override public void close() {
            org.springframework.security.core.context.SecurityContextHolder.clearContext(); context.close();
        }
    }

    @Test void graphqlSellerHistoryAndBuyerOrderExposeTransferredMembershipWithoutChangingOwnershipAccess() throws Exception {
        var a=create(300);bid(buyer,a.id(),"450");past(a.id(),dbNow().minusMinutes(1));service.get(a.id(),buyer);
        var paid=service.pay(buyer,UUID.randomUUID(),a.id(),null);
        try(var api=pricingApi()) {
            signedIn(seller,cz.fit.cvut.seatlock.domain.enums.Role.ROLE_CUSTOMER);
            api.tester().document("query($id:ID!){getOrderById(id:$id){id tickets{id transferred}} getOrders{id activity{name} tickets{id transferred}}}")
                    .variable("id",order.toString()).execute().errors().verify()
                    .path("getOrderById.tickets[0].transferred").entity(Boolean.class).isEqualTo(true)
                    .path("getOrders[0].tickets[0].transferred").entity(Boolean.class).isEqualTo(true);
            signedIn(buyer,cz.fit.cvut.seatlock.domain.enums.Role.ROLE_CUSTOMER);
            api.tester().document("query($id:ID!){getOrderById(id:$id){id totalPriceExact tickets{id transferred}} getOrders{id tickets{id transferred}}}")
                    .variable("id",paid.buyerOrderId().toString()).execute().errors().verify()
                    .path("getOrderById.totalPriceExact").entity(String.class).isEqualTo("450")
                    .path("getOrderById.tickets[0].transferred").entity(Boolean.class).isEqualTo(false)
                    .path("getOrders[0].tickets[0].transferred").entity(Boolean.class).isEqualTo(false);
        }
    }

    private PricingGraphQl pricingApi() throws Exception {
        var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        context.registerBean(DSLContext.class, () -> dsl);
        context.registerBean(org.springframework.transaction.PlatformTransactionManager.class, () -> manager);
        context.registerBean(cz.fit.cvut.seatlock.es_documents.ActivitySearchRepository.class,
                () -> org.mockito.Mockito.mock(cz.fit.cvut.seatlock.es_documents.ActivitySearchRepository.class));
        context.registerBean(org.springframework.graphql.execution.BatchLoaderRegistry.class, () -> new org.springframework.graphql.execution.DefaultBatchLoaderRegistry());
        context.registerBean(org.springframework.graphql.data.method.annotation.support.AnnotatedControllerConfigurer.class);
        context.register(WaitingListChanges.class,SocketAvailabilityClient.class);
        context.register(PricingWiring.class); context.refresh();
        var builder = org.springframework.graphql.execution.GraphQlSource.schemaResourceBuilder().schemaResources(
                new org.springframework.core.io.support.PathMatchingResourcePatternResolver().getResources("classpath:graphql/*.graphqls"));
        for (var configurer : context.getBeansOfType(org.springframework.graphql.execution.RuntimeWiringConfigurer.class).values()) builder.configureRuntimeWiring(configurer);
        builder.exceptionResolvers(List.of(context.getBean(org.springframework.graphql.data.method.annotation.support.AnnotatedControllerConfigurer.class).getExceptionResolver()));
        var execution = new org.springframework.graphql.execution.DefaultExecutionGraphQlService(builder.build());
        execution.addDataLoaderRegistrar(context.getBean(org.springframework.graphql.execution.BatchLoaderRegistry.class));
        var tester = org.springframework.graphql.test.tester.ExecutionGraphQlServiceTester.create(execution);
        return new PricingGraphQl(context, tester);
    }

    private void signedIn(UUID id, cz.fit.cvut.seatlock.domain.enums.Role role) {
        var principal = new cz.fit.cvut.seatlock.security.SeatlockUserDetails(id, id + "@example.invalid", "unused", List.of(role));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    private Map<String, Object> pricingInput(String name, List<Map<String, Object>> zones, boolean required) {
        var category = dsl.select(ACTIVITY.ACTIVITY_CATEGORY_ID).from(ACTIVITY).where(ACTIVITY.ID.eq(activity)).fetchSingle(ACTIVITY.ACTIVITY_CATEGORY_ID);
        return new HashMap<>(Map.of("name", name, "date", LocalDate.now(ZoneId.of("Europe/Prague")).plusDays(7).toString(),
                "startTime", "18:00", "endTime", "20:00", "categoryId", category.toString(), "hallId", hall.toString(),
                "priceZones", zones, "requireSeatPricing", required));
    }

    private UUID hallSeat(int row, int number) {
        UUID id = UUID.randomUUID(); dsl.insertInto(SEAT).set(SEAT.ID, id).set(SEAT.HALL_ID, hall)
                .set(SEAT.ROW_NUMBER, row).set(SEAT.SEAT_NUMBER, number).execute(); return id;
    }
    private static final String CREATE_PRICED = "mutation($input:ActivityInput!){createActivity(input:$input)}";

    @Test void graphqlCreatesPricedEventSeatMapCheckoutAndAuctionWithExactDifferentNominalsAtomically() throws Exception {
        UUID firstSeat = hallSeat(10, 1), secondSeat = hallSeat(20, 1), unsoldSeat = hallSeat(30, 1);
        String exact = "123.456789012345678901234567890";
        String name = "One-request priced event " + UUID.randomUUID();
        try (var api = pricingApi()) {
            signedIn(seller, cz.fit.cvut.seatlock.domain.enums.Role.ROLE_ADMIN);
            api.tester().document("query($id:ID!){getHallSeatMap(id:$id){rows{number seats{id rowNumber seatNumber}}}}")
                    .variable("id", hall.toString()).execute().errors().verify().path("getHallSeatMap.rows").entityList(Object.class).hasSize(4);
            api.tester().document(CREATE_PRICED).variable("input", pricingInput(name, List.of(
                    Map.of("ticketType", "STANDARD", "priceExact", "500", "seatIds", List.of(firstSeat.toString())),
                    Map.of("ticketType", "STANDARD", "priceExact", exact, "seatIds", List.of(secondSeat.toString()))), true))
                    .execute().errors().verify().path("createActivity").entity(Boolean.class).isEqualTo(true);
            UUID created = new ActivityRepository(dsl).findByName(name).orElseThrow().getId();
            var map = api.context().getBean(ActivityService.class).getSeatMap(created);
            assertThat(map.priceZones()).hasSize(2).extracting(PriceZoneInfo::type).containsOnly(cz.fit.cvut.seatlock.domain.enums.TicketType.STANDARD);
            assertThat(map.rows().stream().flatMap(r -> r.tickets().stream()).filter(t -> t.id().equals(firstSeat)).findFirst().orElseThrow().priceExact()).isEqualTo("500");
            assertThat(map.rows().stream().flatMap(r -> r.tickets().stream()).filter(t -> t.id().equals(secondSeat)).findFirst().orElseThrow().priceExact()).isEqualTo(exact);
            assertThat(map.rows().stream().flatMap(r -> r.tickets().stream()).filter(t -> t.id().equals(unsoldSeat)).findFirst().orElseThrow().priceExact()).isNull();
            api.tester().document("query($id:ID!){getSeatMap(id:$id){rows{number tickets{id price priceExact}}priceZones{type priceExact}}}")
                    .variable("id", created.toString()).execute().errors().verify().path("getSeatMap.priceZones").entityList(Object.class).hasSize(2);
            signedIn(buyer, cz.fit.cvut.seatlock.domain.enums.Role.ROLE_CUSTOMER);
            int existingOrders = dsl.fetchCount(APP_ORDER);
            api.tester().document("mutation($id:ID!,$seats:[ID!]!){checkout(activityId:$id,seatIds:$seats){activityId}}")
                    .variable("id", created.toString()).variable("seats", List.of(unsoldSeat.toString())).execute()
                    .errors().satisfy(errors -> assertThat(errors).hasSize(1));
            assertThat(dsl.fetchCount(APP_ORDER)).isEqualTo(existingOrders);
            api.tester().document("mutation($id:ID!,$seats:[ID!]!){checkout(activityId:$id,seatIds:$seats){activityId purchasedSeatIds}}")
                    .variable("id", created.toString()).variable("seats", List.of(firstSeat.toString(), secondSeat.toString())).execute()
                    .errors().verify().path("checkout.purchasedSeatIds").entityList(String.class).hasSize(2);
            var bought = dsl.select(TICKET.ID, TICKET.ORDER_ID, TICKET.PURCHASE_PRICE).from(TICKET).join(OFFER).on(TICKET.OFFER_ID.eq(OFFER.ID))
                    .where(OFFER.ACTIVITY_ID.eq(created)).and(TICKET.SEAT_ID.eq(secondSeat)).fetchSingle();
            assertThat(bought.get(TICKET.PURCHASE_PRICE)).isEqualByComparingTo(exact);
            api.tester().document("query($id:ID!){getOrderById(id:$id){totalPriceExact tickets{id}}}")
                    .variable("id", bought.get(TICKET.ORDER_ID).toString()).execute().errors().verify()
                    .path("getOrderById.totalPriceExact").entity(String.class).isEqualTo("623.456789012345678901234567890");
            api.tester().document("{getOrders{totalPriceExact}}").execute().errors().verify()
                    .path("getOrders[0].totalPriceExact").entity(String.class).isEqualTo("623.456789012345678901234567890");
            var listing = api.context().getBean(AuctionService.class).create(buyer, UUID.randomUUID(), new CreateAuctionRequest(bought.get(TICKET.ID), 3600L));
            assertThat(listing.originalPrice()).isEqualByComparingTo(exact);
            assertThat(listing.minimumIncrement()).isEqualByComparingTo("1.23456789012345678901234567890");
            assertThat(listing.startingPrice()).isEqualByComparingTo("111.1111101111111110111111111010");
        }
    }

    @Test void graphqlPricingRejectsForeignDuplicateEmptyAndConflictingGroupsWithoutLeavingEvent() throws Exception {
        UUID seat = hallSeat(10, 1), foreignHall = UUID.randomUUID(), foreignSeat = UUID.randomUUID();
        dsl.insertInto(HALL).set(HALL.ID, foreignHall).set(HALL.NAME, "Foreign " + foreignHall).set(HALL.ADDRESS, "Foreign street " + foreignHall).set(HALL.CITY, "Prague").execute();
        dsl.insertInto(SEAT).set(SEAT.ID, foreignSeat).set(SEAT.HALL_ID, foreignHall).set(SEAT.ROW_NUMBER, 1).set(SEAT.SEAT_NUMBER, 1).execute();
        List<Map<String, Object>> invalidZones = List.of(
                Map.of("ticketType", "STANDARD", "priceExact", "500", "seatIds", List.of(foreignSeat.toString())),
                Map.of("ticketType", "STANDARD", "priceExact", "500", "seatIds", List.of(UUID.randomUUID().toString())),
                Map.of("ticketType", "STANDARD", "priceExact", "500", "seatIds", List.of(seat.toString(), seat.toString())),
                Map.of("ticketType", "STANDARD", "priceExact", "500", "seatIds", List.of()),
                Map.of("ticketType", "STANDARD", "priceExact", "0", "seatIds", List.of(seat.toString())),
                Map.of("ticketType", "STANDARD", "priceExact", "500.01", "price", 500.0, "seatIds", List.of(seat.toString())));
        List<String> codes = List.of("SEAT_NOT_IN_HALL", "SEAT_NOT_IN_HALL", "DUPLICATE_SEAT_PRICE", "EMPTY_PRICE_ZONE", "INVALID_PRICE", "PRICE_FIELDS_CONFLICT");
        try (var api = pricingApi()) {
            signedIn(seller, cz.fit.cvut.seatlock.domain.enums.Role.ROLE_ADMIN);
            int before = dsl.fetchCount(ACTIVITY), beforeOffers = dsl.fetchCount(OFFER);
            for (int i = 0; i < invalidZones.size(); i++) {
                String code = codes.get(i);
                api.tester().document(CREATE_PRICED).variable("input", pricingInput("Rejected " + UUID.randomUUID(), List.of(invalidZones.get(i)), true))
                        .execute().errors().satisfy(errors -> assertThat(errors).hasSize(1).allSatisfy(e ->
                                assertThat(e.getExtensions()).containsEntry("code", code)));
                assertThat(dsl.fetchCount(ACTIVITY)).isEqualTo(before); assertThat(dsl.fetchCount(OFFER)).isEqualTo(beforeOffers);
            }
            api.tester().document(CREATE_PRICED).variable("input", pricingInput("Cross-group duplicate", List.of(
                    Map.of("ticketType", "STANDARD", "priceExact", "500", "seatIds", List.of(seat.toString())),
                    Map.of("ticketType", "VIP", "priceExact", "750", "seatIds", List.of(seat.toString()))), true)).execute()
                    .errors().satisfy(errors -> assertThat(errors).hasSize(1).allSatisfy(e -> assertThat(e.getExtensions()).containsEntry("code", "DUPLICATE_SEAT_PRICE")));
            api.tester().document(CREATE_PRICED).variable("input", pricingInput("Missing pricing", List.of(), true)).execute()
                    .errors().satisfy(errors -> assertThat(errors).hasSize(1).allSatisfy(e -> assertThat(e.getExtensions()).containsEntry("code", "SEAT_PRICING_REQUIRED")));
            assertThat(dsl.fetchCount(ACTIVITY)).isEqualTo(before);
        }
    }

    @Test void graphqlCreationRemainsCompatibleWithLegacyFloatAndExplicitDraftAndEnforcesRolesAndBan() throws Exception {
        UUID seat = hallSeat(10, 1);
        try (var api = pricingApi()) {
            var valid = pricingInput("Legacy price " + UUID.randomUUID(), List.of(Map.of("ticketType", "VIP", "price", 500.25, "seatIds", List.of(seat.toString()))), true);
            signedIn(buyer, cz.fit.cvut.seatlock.domain.enums.Role.ROLE_CUSTOMER);
            int before = dsl.fetchCount(ACTIVITY);
            api.tester().document(CREATE_PRICED).variable("input", valid).execute().errors().satisfy(errors -> assertThat(errors).hasSize(1));
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            api.tester().document(CREATE_PRICED).variable("input", valid).execute().errors().satisfy(errors -> assertThat(errors).hasSize(1));
            assertThat(dsl.fetchCount(ACTIVITY)).isEqualTo(before);
            signedIn(seller, cz.fit.cvut.seatlock.domain.enums.Role.ROLE_ADMIN);
            dsl.update(APP_USER).set(APP_USER.ACCOUNT_STATUS, "BANNED").where(APP_USER.ID.eq(seller)).execute();
            api.tester().document(CREATE_PRICED).variable("input", valid).execute().errors().satisfy(errors -> assertThat(errors).hasSize(1)
                    .allSatisfy(e -> assertThat(e.getExtensions()).containsEntry("code", "ACCOUNT_BANNED")));
            assertThat(dsl.fetchCount(ACTIVITY)).isEqualTo(before);
            dsl.update(APP_USER).set(APP_USER.ACCOUNT_STATUS, "ACTIVE").where(APP_USER.ID.eq(seller)).execute();
            api.tester().document(CREATE_PRICED).variable("input", valid).execute().errors().verify().path("createActivity").entity(Boolean.class).isEqualTo(true);
            var draft = pricingInput("Legacy draft " + UUID.randomUUID(), List.of(), false);
            draft.put("date", LocalDate.now(ZoneId.of("Europe/Prague")).plusDays(8).toString()); draft.remove("requireSeatPricing");
            api.tester().document(CREATE_PRICED).variable("input", draft).execute().errors().verify().path("createActivity").entity(Boolean.class).isEqualTo(true);
        }
    }

    @Test void graphqlDatabaseFailureRollsBackEventAndEveryPreviouslyInsertedOfferAndSeatMapping() throws Exception {
        UUID firstSeat = hallSeat(10, 1), secondSeat = hallSeat(20, 1);
        dsl.execute("CREATE FUNCTION reject_test_price() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.price=123.45 THEN RAISE EXCEPTION 'fixture failure'; END IF; RETURN NEW; END $$");
        dsl.execute("CREATE TRIGGER reject_test_price BEFORE INSERT ON offer FOR EACH ROW EXECUTE FUNCTION reject_test_price()");
        try (var api = pricingApi()) {
            signedIn(seller, cz.fit.cvut.seatlock.domain.enums.Role.ROLE_ADMIN);
            int events = dsl.fetchCount(ACTIVITY), offers = dsl.fetchCount(OFFER), mappings = dsl.fetchCount(DSL.table("offer_seat"));
            api.tester().document(CREATE_PRICED).variable("input", pricingInput("Rollback " + UUID.randomUUID(), List.of(
                    Map.of("ticketType", "STANDARD", "priceExact", "500", "seatIds", List.of(firstSeat.toString())),
                    Map.of("ticketType", "ECONOMY", "priceExact", "123.45", "seatIds", List.of(secondSeat.toString()))), true))
                    .execute().errors().satisfy(errors -> assertThat(errors).hasSize(1));
            assertThat(dsl.fetchCount(ACTIVITY)).isEqualTo(events); assertThat(dsl.fetchCount(OFFER)).isEqualTo(offers);
            assertThat(dsl.fetchCount(DSL.table("offer_seat"))).isEqualTo(mappings);
        }
    }

}

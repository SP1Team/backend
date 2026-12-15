package cz.fit.cvut.seatlock.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cz.fit.cvut.seatlock.domain.enums.AuctionStatus;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.*;
import cz.fit.cvut.seatlock.repository.*;
import org.jooq.conf.Settings;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static cz.fit.cvut.seatlock.domain.enums.AuctionBidType.*;
import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "SEATLOCK_AUCTION_POSTGRES_TESTS", matches = "true")
class AutoBiddingPostgresTest extends AuctionPostgresFixture {
    private static SetAutoBidRequest limit(String amount) {
        return new SetAutoBidRequest(new BigDecimal(amount));
    }

    private AutoBidResponse enable(UUID actor, UUID id, String amount) {
        return service.setAutoBid(actor, UUID.randomUUID(), id, limit(amount));
    }

    private void assertLeader(UUID id, UUID user, String price) {
        var detail = service.get(id, user);
        assertThat(detail.leading()).isTrue();
        assertThat(detail.currentPrice()).isEqualByComparingTo(price);
    }

    private List<AuctionBidResponse> history(UUID id) {
        return service.history(id, buyer, 0, 100).items();
    }

    private void assertPrices(UUID id, String... amounts) {
        var entries = history(id);
        assertThat(entries).hasSize(amounts.length);
        for (int i = 0; i < amounts.length; i++) {
            assertThat(entries.get(i).amount()).isEqualByComparingTo(amounts[i]);
        }
    }

    @Test void originalFiveHundredScenarioStoresOnlyActualBidsAndNeverRaisesAlone() {
        var auction = create(300);
        var id = auction.id();
        assertThat(auction.minimumIncrement()).isEqualByComparingTo("5");
        assertThat(enable(buyer, id, "650").active()).isTrue();
        assertLeader(id, buyer, "450");
        assertCode(() -> service.cancel(seller, UUID.randomUUID(), id), "CANCELLATION_FORBIDDEN");
        var firstManual = bid(other, id, "500");
        assertLeader(id, buyer, "505");
        bid(other, id, "550");
        assertLeader(id, buyer, "555");
        bid(other, id, "660");
        assertLeader(id, other, "660");
        assertPrices(id, "450", "500", "505", "550", "555", "660");
        assertThat(history(id)).extracting(AuctionBidResponse::type)
                .containsExactly(AUTOMATIC, MANUAL, AUTOMATIC, MANUAL, AUTOMATIC, MANUAL);
        assertThat(history(id)).extracting(AuctionBidResponse::own)
                .containsExactly(true, false, true, false, true, false);
        assertThat(new AuctionBidRepository(dsl).findByAuctionId(id)).extracting(bid -> bid.getId())
                .containsExactlyElementsOf(history(id).stream().map(AuctionBidResponse::id).toList());
        assertThat(service.history(id, other, 1, 1).items()).containsExactly(firstManual);
        assertThat(service.myAutoBid(buyer, id).maximumAmount()).isEqualByComparingTo("650");
    }

    @Test void settingOrRaisingAsLeaderNeverBidsAgainstOneselfAndDisablingDoesNotRetract() {
        var id = create(300).id();
        bid(buyer, id, "500");
        enable(buyer, id, "550");
        var raised = enable(buyer, id, "650");
        assertThat(raised.maximumAmount()).isEqualByComparingTo("650");
        assertPrices(id, "500");
        assertCode(() -> enable(buyer, id, "650.00"), "AUTO_BID_NOT_INCREASED");
        assertCode(() -> enable(buyer, id, "649.99"), "AUTO_BID_NOT_INCREASED");
        assertThat(service.myAutoBid(buyer, id)).isEqualTo(raised);
        assertThat(service.disableAutoBid(buyer, UUID.randomUUID(), id).active()).isFalse();
        assertLeader(id, buyer, "500");
        bid(other, id, "505");
        assertLeader(id, other, "505");
        assertPrices(id, "500", "505");
        enable(buyer, id, "600");
        assertLeader(id, buyer, "510");
        assertThat(dsl.fetchCount(AUTO_BID)).isOne();
    }

    @ParameterizedTest
    @CsvSource({"645,650,true", "645.00000000000000000001,645.00000000000000000001,false",
            "649.99,649.99,false", "650,650,false", "650.01,650.01,false"})
    void manualBidIsBindingAndRequiresAFullResponseStep(String amount, String expectedPrice, boolean automatic) {
        var id = create(300).id();
        enable(buyer, id, "650");
        bid(other, id, amount);
        assertLeader(id, automatic ? buyer : other, expectedPrice);
        assertThat(history(id)).hasSize(automatic ? 3 : 2);
    }

    @Test void twoStrongestOfThreeCompeteAtExactNecessaryPriceWithNoIntermediateBids() {
        var id = create(300).id();
        var third = UUID.randomUUID();
        dsl.insertInto(APP_USER).set(APP_USER.ID, third).set(APP_USER.EMAIL, third + "@example.invalid")
                .set(APP_USER.PASSWORD, "unused").set(APP_USER.NAME, "Test").set(APP_USER.SURNAME, "User")
                .set(APP_USER.ROLE, "ROLE_CUSTOMER").execute();
        enable(buyer, id, "650");
        enable(other, id, "525.1234567890123456789");
        assertLeader(id, buyer, "530.1234567890123456789");
        assertThat(service.list(other, "participating", null, null, "", "endsAt", 0, 20).total()).isOne();
        enable(third, id, "700");
        assertLeader(id, third, "655");
        enable(other, id, "702.234567890123456789");
        assertLeader(id, other, "702.234567890123456789");
        assertPrices(id, "450", "530.1234567890123456789", "655", "702.234567890123456789");
        assertThat(history(id)).extracting(AuctionBidResponse::type).containsOnly(AUTOMATIC);
    }

    @Test void tiedLimitsFavorTheFirstToSetThatAmountAndRaisingChangesPriority() {
        var id = create(300).id();
        var first = enable(buyer, id, "500");
        var second = enable(other, id, "650.00");
        assertLeader(id, other, "505");
        var raised = enable(buyer, id, "650");
        assertThat(first.updatedAt()).isBefore(second.updatedAt());
        assertThat(second.updatedAt()).isBefore(raised.updatedAt());
        assertLeader(id, other, "650");
        assertPrices(id, "450", "505", "650");
        assertThat(service.get(id, buyer).nextBidAmount()).isEqualByComparingTo("655");
    }

    @Test void reEnablingRestartsPriorityAndTheActualMaximumAloneClosesBidding() {
        var id = create(300).id();
        enable(buyer, id, "750");
        assertLeader(id, buyer, "450");
        service.disableAutoBid(buyer, UUID.randomUUID(), id);
        enable(other, id, "750");
        assertLeader(id, other, "455");
        assertThat(service.get(id, other).status()).isEqualTo(AuctionStatus.ACTIVE);
        assertThat(enable(buyer, id, "750.00").active()).isFalse();
        var closed = service.get(id, other);
        assertThat(closed.status()).isEqualTo(AuctionStatus.AWAITING_PAYMENT);
        assertThat(closed.winner()).isTrue();
        assertThat(closed.completedAt()).isEqualTo(history(id).getLast().placedAt());
        assertThat(closed.paymentDeadline()).isEqualTo(closed.completedAt().plusSeconds(3600));
        assertPrices(id, "450", "455", "750");
        assertThat(dsl.fetchCount(AUTO_BID, AUTO_BID.STATUS.eq("ACTIVE"))).isZero();
        assertCode(() -> enable(other, id, "750"), "AUCTION_CLOSED");
        assertCode(() -> service.disableAutoBid(buyer, UUID.randomUUID(), id), "AUCTION_CLOSED");
        assertCode(() -> bid(buyer, id, "750"), "AUCTION_CLOSED");
    }

    @Test void exactManualResponseAtMaximumClosesButRemainingFractionOfAStepDoesNot() {
        var id = create(300).id();
        enable(buyer, id, "750");
        bid(other, id, "745");
        assertLeader(id, buyer, "750");
        assertThat(service.get(id, buyer).winner()).isTrue();
        var second = service.create(seller, UUID.randomUUID(), new CreateAuctionRequest(newTicket(new BigDecimal("500")), 300L)).id();
        enable(buyer, second, "750");
        bid(other, second, "745.0001");
        assertLeader(second, other, "745.0001");
        assertThat(service.get(second, buyer).nextBidAmount()).isNull();
        assertThat(service.get(second, buyer).status()).isEqualTo(AuctionStatus.ACTIVE);
        assertCode(() -> enable(other, second, "750"), "AUTO_BID_OUT_OF_RANGE");
        assertCode(() -> bid(buyer, second, "750"), "BID_OUT_OF_RANGE");
    }

    @Test void validatesIdentityAmountAccountStateAndPausedRespondersOnEveryCommand() {
        var id = create(300).id();
        assertCode(() -> enable(null, id, "600"), "UNAUTHORIZED");
        assertCode(() -> service.myAutoBid(null, id), "UNAUTHORIZED");
        assertCode(() -> enable(seller, id, "650"), "SELF_BID_FORBIDDEN");
        assertCode(() -> service.disableAutoBid(seller, UUID.randomUUID(), id), "SELF_BID_FORBIDDEN");
        assertCode(() -> enable(buyer, id, "0"), "INVALID_REQUEST");
        assertCode(() -> enable(buyer, id, "1E+100000000"), "INVALID_REQUEST");
        assertCode(() -> enable(buyer, id, "449.99"), "AUTO_BID_OUT_OF_RANGE");
        assertCode(() -> enable(buyer, id, "750.00000000000000001"), "AUTO_BID_OUT_OF_RANGE");
        assertThat(dsl.fetchCount(AUTO_BID)).isZero();
        enable(buyer, id, "700");
        assertCode(() -> enable(other, id, "454.99"), "AUTO_BID_OUT_OF_RANGE");
        dsl.update(APP_USER).set(APP_USER.ACCOUNT_STATUS, "BANNED").where(APP_USER.ID.eq(buyer)).execute();
        assertThatThrownBy(() -> enable(buyer, id, "710")).isInstanceOf(AccountBannedException.class);
        assertThatThrownBy(() -> service.disableAutoBid(buyer, UUID.randomUUID(), id)).isInstanceOf(AccountBannedException.class);
        bid(other, id, "500");
        assertLeader(id, other, "500");
        dsl.update(APP_USER).set(APP_USER.ACCOUNT_STATUS, "ACTIVE").set(APP_USER.RESTRICTION_VERSION, 1L)
                .where(APP_USER.ID.eq(buyer)).execute();
        assertThatThrownBy(() -> enable(buyer, id, "720")).isInstanceOf(RestrictionSyncPendingException.class);
        bid(other, id, "510");
        assertLeader(id, other, "510");
        dsl.update(APP_USER).set(APP_USER.RESTRICTION_SYNCED_VERSION, 1L).where(APP_USER.ID.eq(buyer)).execute();
        bid(other, id, "520");
        assertLeader(id, buyer, "525");
        assertPrices(id, "450", "500", "510", "520", "525");
    }

    @Test void expiredAuctionsCloseOnceWithoutAutomaticBidsOrLateMutations() throws Exception {
        var id = create(300).id();
        enable(buyer, id, "700");
        var end = dbNow().minusMinutes(5);
        past(id, end);
        var results = race(() -> service.finishNextDue(), () -> enable(other, id, "645"),
                () -> service().disableAutoBid(buyer, UUID.randomUUID(), id));
        assertThat(results.stream().filter(AuctionException.class::isInstance)).hasSize(2);
        var closed = service.get(id, buyer);
        assertThat(closed.status()).isEqualTo(AuctionStatus.AWAITING_PAYMENT);
        assertThat(closed.completedAt()).isEqualTo(end.toInstant(ZoneOffset.UTC));
        assertThat(closed.winner()).isTrue();
        assertThat(service.myAutoBid(buyer, id).active()).isFalse();
        assertPrices(id, "450");
        assertThat(dsl.fetchCount(AUTO_BID, AUTO_BID.STATUS.eq("ACTIVE"))).isZero();
    }

    @Test void concurrentIdenticalLimitsKeepTheFirstAcceptedPriorityAcrossProcesses() throws Exception {
        var id = create(300).id();
        var results = race(() -> enable(buyer, id, "675"), () -> service().setAutoBid(other, UUID.randomUUID(), id, limit("675.00")));
        assertThat(results).allMatch(AutoBidResponse.class::isInstance);
        var mine = service.myAutoBid(buyer, id);
        var theirs = service.myAutoBid(other, id);
        assertThat(mine.updatedAt()).isNotEqualTo(theirs.updatedAt());
        var first = mine.updatedAt().isBefore(theirs.updatedAt()) ? buyer : other;
        assertLeader(id, first, "675");
        assertPrices(id, "450", "675");
        assertThat(service.history(id, first, 0, 100).items()).allMatch(AuctionBidResponse::own);
    }

    @Test void concurrentManualAndAutomaticCommandsCannotLoseOrDuplicateAResponse() throws Exception {
        var id = create(300).id();
        var results = race(() -> enable(buyer, id, "650"), () -> bid(other, id, "500"));
        assertThat(results.getFirst()).isInstanceOf(AutoBidResponse.class);
        assertThat(results.getLast()).isInstanceOf(AuctionBidResponse.class);
        assertLeader(id, buyer, "505");
        var bids = history(id);
        assertThat(bids).hasSizeBetween(2, 3);
        if (bids.size() == 2) assertPrices(id, "500", "505");
        else assertPrices(id, "450", "500", "505");
        assertThat(bids.getLast().type()).isEqualTo(AUTOMATIC);
        var finishing = race(() -> service.disableAutoBid(buyer, UUID.randomUUID(), id), () -> bid(other, id, "550"));
        assertThat(finishing.getFirst()).isInstanceOf(AutoBidResponse.class);
        assertThat(finishing.getLast()).isInstanceOf(AuctionBidResponse.class);
        assertThat(service.myAutoBid(buyer, id).active()).isFalse();
        if (service.get(id, other).leading()) assertLeader(id, other, "550");
        else assertLeader(id, buyer, "555");
        bid(other, id, "560");
        assertLeader(id, other, "560");
    }

    @Test void replayIsDurableDoesNotResetPriorityAndCannotUndoANewerCommand() throws Exception {
        var id = create(300).id();
        var set = UUID.randomUUID();
        var first = race(() -> service.setAutoBid(buyer, set, id, limit("650")),
                () -> service().setAutoBid(buyer, set, id, limit("650.00")));
        assertThat(first.getFirst()).isInstanceOf(AutoBidResponse.class).isEqualTo(first.getLast());
        assertPrices(id, "450");
        assertCode(() -> service.setAutoBid(buyer, set, id, limit("651")), "IDEMPOTENCY_CONFLICT");
        assertCode(() -> service.disableAutoBid(buyer, set, id), "IDEMPOTENCY_CONFLICT");
        var manual = UUID.randomUUID();
        var request = new PlaceAuctionBidRequest(new BigDecimal("500"));
        var placed = race(() -> service.bid(other, manual, id, request), () -> service().bid(other, manual, id, request));
        assertThat(placed.getFirst()).isInstanceOf(AuctionBidResponse.class).isEqualTo(placed.getLast());
        assertPrices(id, "450", "500", "505");
        var disable = UUID.randomUUID();
        var disabled = service.disableAutoBid(buyer, disable, id);
        assertThat(service().setAutoBid(buyer, set, id, limit("650"))).isEqualTo(disabled);
        var raised = enable(buyer, id, "700");
        assertThat(service().disableAutoBid(buyer, disable, id)).isEqualTo(raised);
        assertPrices(id, "450", "500", "505");
        assertThat(dsl.fetchCount(AUTO_BID)).isOne();
        assertThat(dsl.fetchCount(AUCTION_COMMAND)).isEqualTo(5);
    }

    @Test void blockedAutomaticBidChecksModerationAfterTheAccountLock() throws Exception {
        var id = create(300).id();
        enable(buyer, id, "650");
        try (var executor = Executors.newSingleThreadExecutor(); var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            connection.createStatement().execute("UPDATE app_user SET account_status='BANNED' WHERE id='" + buyer + "'");
            var future = executor.submit(() -> bid(other, id, "500"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline && !dsl.fetchExists(DSL.table("pg_stat_activity"),
                    DSL.field("wait_event_type").eq("Lock"))) Thread.sleep(10);
            assertThat(future.isDone()).isFalse();
            connection.commit();
            assertThat(future.get(10, TimeUnit.SECONDS).type()).isEqualTo(MANUAL);
            assertLeader(id, other, "500");
        }
    }

    @Test void settingBlockedBeyondDeadlineCannotInsertALimitOrBid() throws Exception {
        var id = create(1).id();
        try (var executor = Executors.newSingleThreadExecutor(); var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            connection.createStatement().execute("SELECT id FROM app_user WHERE id='" + buyer + "' FOR UPDATE");
            var future = executor.submit(() -> capture(() -> enable(buyer, id, "650")));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline && !dsl.fetchExists(DSL.table("pg_stat_activity"),
                    DSL.field("wait_event_type").eq("Lock"))) Thread.sleep(10);
            assertThat(future.isDone()).isFalse();
            connection.createStatement().execute("SELECT pg_sleep(1.05)");
            connection.commit();
            assertThat(future.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(AuctionException.class,
                    ex -> assertThat(ex.getCode()).isEqualTo("AUCTION_CLOSED"));
            assertThat(dsl.fetchCount(AUTO_BID)).isZero();
            assertThat(dsl.fetchCount(AUCTION_BID)).isZero();
            assertThat(dsl.select(AUCTION.STATUS).from(AUCTION).fetchSingle(AUCTION.STATUS)).isEqualTo("EXPIRED");
        }
    }

    @Test void failedAutomaticInsertRollsBackLimitManualBidAndCommandAndPermitsRetry() {
        var id = create(300).id();
        var key = UUID.randomUUID();
        String check = "ALTER TABLE auction_bid ADD CONSTRAINT fixture_reject_auto CHECK (type <> 'AUTOMATIC') NOT VALID";
        String release = "ALTER TABLE auction_bid DROP CONSTRAINT fixture_reject_auto";
        dsl.execute(check);
        assertThatThrownBy(() -> service.setAutoBid(buyer, key, id, limit("650"))).isInstanceOf(org.jooq.exception.DataAccessException.class);
        assertThat(dsl.fetchCount(AUTO_BID)).isZero();
        assertThat(dsl.fetchCount(AUCTION_COMMAND)).isOne();
        assertThat(service.get(id, buyer).hasBids()).isFalse();
        dsl.execute(release);
        service.setAutoBid(buyer, key, id, limit("650"));
        dsl.execute(check);
        var manual = UUID.randomUUID();
        var request = new PlaceAuctionBidRequest(new BigDecimal("500"));
        assertThatThrownBy(() -> service.bid(other, manual, id, request)).isInstanceOf(org.jooq.exception.DataAccessException.class);
        assertPrices(id, "450");
        assertLeader(id, buyer, "450");
        assertThat(dsl.fetchCount(AUCTION_COMMAND)).isEqualTo(2);
        dsl.execute(release);
        service.bid(other, manual, id, request);
        assertPrices(id, "450", "500", "505");
    }

    @Test void failedPrivateWritesKeepConfidentialRowDataOutOfErrorLogs() {
        var id = create(300).id();
        var secret = "623.45678901234567890123456789";
        dsl.execute("ALTER TABLE auto_bid ADD CONSTRAINT fixture_reject_setting CHECK (status <> 'ACTIVE')");
        assertThatThrownBy(() -> enable(buyer, id, secret))
                .isInstanceOf(org.jooq.exception.DataAccessException.class)
                .hasStackTraceContaining("Automatic bidding write failed")
                .satisfies(failure -> assertThat(failure).hasNoCause().hasMessageNotContaining(secret));
        assertThat(dsl.fetchCount(AUTO_BID)).isZero();
        assertThat(dsl.fetchCount(AUCTION_BID)).isZero();
    }

    @Test void secretLimitAppearsOnlyInItsOwnersResponseAndNeverInSqlLogsOrPublicJson() {
        var id = create(300).id();
        var secret = "623.45678901234567890123456789";
        var mapper = JsonMapper.builder().build();
        var logging = DSL.using(dsl.configuration().derive(new Settings().withRenderSchema(false).withExecuteLogging(true)));
        var trading = proxy(new AuctionService(logging, new AuctionRepository(logging), new AuctionBidRepository(logging),
                new AutoBidRepository(logging)), AuctionService.class);
        Logger logger = (Logger) LoggerFactory.getLogger("org.jooq.tools.LoggerListener");
        Level previous = logger.getLevel();
        ListAppender<ILoggingEvent> output = new ListAppender<>();
        output.start();
        logger.addAppender(output);
        logger.setLevel(Level.DEBUG);
        try {
            var request = limit(secret);
            var own = trading.setAutoBid(buyer, UUID.randomUUID(), id, request);
            assertThat(mapper.writeValueAsString(own)).contains("\"maximumAmount\":\"" + secret + "\"");
            assertThat(trading.myAutoBid(buyer, id)).isEqualTo(own);
            assertThat(request.toString()).doesNotContain(secret);
            assertThat(own.toString()).doesNotContain(secret);
            for (var viewer : List.of(seller, other)) {
                var foreign = trading.myAutoBid(viewer, id);
                assertThat(foreign.maximumAmount()).isNull();
                assertThat(foreign.updatedAt()).isNull();
                assertThat(foreign.active()).isFalse();
            }
            trading.bid(other, UUID.randomUUID(), id, new PlaceAuctionBidRequest(new BigDecimal("500")));
            var json = mapper.writeValueAsString(List.of(trading.get(id, null), trading.get(id, buyer),
                    trading.history(id, null, 0, 20), trading.list(other, "all", null, null, "", "endsAt", 0, 20)));
            assertThat(json).contains("\"type\":\"AUTOMATIC\"", "\"type\":\"MANUAL\"")
                    .doesNotContain(secret, "maximumAmount", "maximum_amount", buyer.toString(), other.toString(), seller.toString());
            assertThat(output.list).isNotEmpty().allSatisfy(line ->
                    assertThat(line.getFormattedMessage()).doesNotContain(secret, "maximum_amount"));
        } finally {
            logger.detachAppender(output);
            logger.setLevel(previous);
            output.stop();
        }
    }
}

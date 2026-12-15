package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.enums.OrderHistorySection;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;

/** Real payment transactions and ownership reads, only on disposable PostgreSQL 55439 schemas. */
@EnabledIfEnvironmentVariable(named = "SEATLOCK_AUCTION_POSTGRES_TESTS", matches = "true")
class OrderOwnershipPostgresTest extends AuctionPostgresFixture {
    private OrderRepository orders;

    @BeforeEach void orderSetup() { orders = new OrderRepository(dsl); }

    @Test void allSoldFutureOrderIsOnlyHistoryWithOriginalPaymentSeatsAndExactTotal() {
        UUID second = newTicket(new BigDecimal("700"));
        dsl.update(APP_ORDER).set(APP_ORDER.TOTAL_PRICE, new BigDecimal("1200.25")).where(APP_ORDER.ID.eq(order)).execute();
        var before = orders.findByIdAsResponseForUser(order, seller).orElseThrow();
        UUID buyerOrder = sell(seller, buyer, ticket);
        assertSummary(order, seller, OrderHistorySection.UPCOMING, 2, 1);
        assertThat(orders.findUpcomingByUserId(seller)).extracting("id").containsExactly(order);
        assertThat(orders.findPastByUserId(seller)).isEmpty();
        sell(seller, other, second);
        assertSummary(order, seller, OrderHistorySection.PAST, 2, 0);
        assertThat(orders.findUpcomingByUserId(seller)).isEmpty();
        assertThat(orders.findPastByUserId(seller)).extracting("id").containsExactly(order);
        var historical = orders.findByIdAsResponseForUser(order, seller).orElseThrow();
        assertThat(historical.status()).isEqualTo("PAID");
        assertThat(historical.totalPriceExact()).isEqualTo("1200.25");
        assertThat(historical.createdAt()).isEqualTo(before.createdAt());
        assertThat(historical.activity()).isEqualTo(before.activity());
        assertThat(historical.tickets()).extracting(OrderTicketResponse::id).containsExactlyInAnyOrder(ticket, second);
        assertThat(historical.tickets()).allMatch(OrderTicketResponse::transferred);
        assertThat(historical.tickets()).extracting(t -> List.of(t.id(), t.rowNumber(), t.seatNumber()))
                .containsExactlyInAnyOrderElementsOf(before.tickets().stream().map(t -> List.of(t.id(), t.rowNumber(), t.seatNumber())).toList());
        assertSummary(buyerOrder, buyer, OrderHistorySection.UPCOMING, 1, 1);
        assertThat(orders.findUpcomingByUserId(buyer)).extracting("id").containsExactly(buyerOrder);
        assertThat(orders.findByIdAsResponseForUser(order, buyer)).isEmpty();
    }

    @Test void activeBuyNowAndAwaitingPaymentRemainOwnedUntilSuccessfulTransfer() {
        var auction = create(1800);
        assertSummary(order, seller, OrderHistorySection.UPCOMING, 1, 1);
        var reservation = service.reserveBuyNow(buyer, UUID.randomUUID(), auction.id());
        assertSummary(order, seller, OrderHistorySection.UPCOMING, 1, 1);
        assertThat(orders.findByUserId(buyer)).isEmpty();
        service.cancelBuyNow(buyer, UUID.randomUUID(), auction.id(), new AuctionPaymentRequest(reservation.buyNowReservationId()));
        bid(buyer, auction.id(), "450");
        past(auction.id(), dbNow().minusMinutes(1));
        assertThat(service.get(auction.id(), buyer).status().name()).isEqualTo("AWAITING_PAYMENT");
        assertSummary(order, seller, OrderHistorySection.UPCOMING, 1, 1);
        assertThat(orders.findByUserId(buyer)).isEmpty();
        var paid = service.pay(buyer, UUID.randomUUID(), auction.id(), null);
        assertSummary(order, seller, OrderHistorySection.PAST, 1, 0);
        assertSummary(paid.buyerOrderId(), buyer, OrderHistorySection.UPCOMING, 1, 1);
    }

    @Test void repeatedResaleAndBuybackDoNotReactivateTheUsersEarlierOrder() {
        UUID buyerOrder = sell(seller, buyer, ticket);
        UUID otherOrder = sell(buyer, other, ticket);
        UUID buybackOrder = sell(other, seller, ticket);
        assertSummary(order, seller, OrderHistorySection.PAST, 1, 0);
        assertSummary(buyerOrder, buyer, OrderHistorySection.PAST, 1, 0);
        assertSummary(otherOrder, other, OrderHistorySection.PAST, 1, 0);
        assertSummary(buybackOrder, seller, OrderHistorySection.UPCOMING, 1, 1);
        assertThat(orders.findUpcomingByUserId(seller)).extracting("id").containsExactly(buybackOrder);
        assertThat(orders.findPastByUserId(seller)).extracting("id").containsExactly(order);
        assertThat(orders.findByIdAsResponseForUser(order, seller).orElseThrow().tickets()).allMatch(OrderTicketResponse::transferred);
    }

    @Test void ordinaryPastAndTodayKeepExistingPragueDateRulesAndEmptyOrdersAreUndated() {
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Prague"));
        dsl.update(ACTIVITY).set(ACTIVITY.DATE, today.minusDays(1)).where(ACTIVITY.ID.eq(activity)).execute();
        assertSummary(order, seller, OrderHistorySection.PAST, 1, 1);
        assertThat(orders.findPastByUserId(seller)).extracting("id").containsExactly(order);
        dsl.update(ACTIVITY).set(ACTIVITY.DATE, today).set(ACTIVITY.END_TIME, LocalTime.MIDNIGHT).where(ACTIVITY.ID.eq(activity)).execute();
        assertSummary(order, seller, OrderHistorySection.UPCOMING, 1, 1);
        UUID empty = UUID.randomUUID();
        dsl.insertInto(APP_ORDER).set(APP_ORDER.ID, empty).set(APP_ORDER.USER_ID, seller).set(APP_ORDER.STATUS, "PAID")
                .set(APP_ORDER.CREATED_AT, dbNow()).set(APP_ORDER.TOTAL_PRICE, BigDecimal.TEN).execute();
        var undated = orders.findByUserId(seller).stream().filter(o -> o.getId().equals(empty)).findFirst().orElseThrow();
        assertThat(undated.getHistorySection()).isEqualTo(OrderHistorySection.UNDATED);
        assertThat(undated.getTotalTicketCount()).isZero();
        assertThat(orders.findUpcomingByUserId(seller)).extracting("id").containsExactly(order);
        assertThat(orders.findPastByUserId(seller)).isEmpty();
    }

    @Test void paymentRollbackAndUncommittedTransferNeverExposeSoldHistory() {
        var auction = create(1800);
        var reservation = service.reserveBuyNow(buyer, UUID.randomUUID(), auction.id());
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            service.pay(buyer, UUID.randomUUID(), auction.id(), new AuctionPaymentRequest(reservation.buyNowReservationId()));
            // Another reader must continue seeing the committed ownership until the transaction commits.
            var independent = new OrderRepository(org.jooq.impl.DSL.using(source, org.jooq.SQLDialect.POSTGRES, new org.jooq.conf.Settings().withRenderSchema(false).withExecuteLogging(false)));
            assertThat(independent.findByIdAsResponseForUser(order, seller).orElseThrow().ownedTicketCount()).isOne();
            status.setRollbackOnly();
        });
        assertSummary(order, seller, OrderHistorySection.UPCOMING, 1, 1);
        assertThat(orders.findByUserId(buyer)).isEmpty();
    }

    @Test void filtersUseCompleteOrderSummaryAfterPartialSale() {
        newTicket(new BigDecimal("700"));
        sell(seller, buyer, ticket);
        var date = dsl.select(ACTIVITY.DATE).from(ACTIVITY).where(ACTIVITY.ID.eq(activity)).fetchSingle(ACTIVITY.DATE);
        var filter = new OrderSearchFilter("Prague", "Category", date, date);
        var filtered = orders.findUpcomingByUserId(seller, filter);
        assertThat(filtered).hasSize(1);
        assertThat(filtered.getFirst().getTotalTicketCount()).isEqualTo(2);
        assertThat(filtered.getFirst().getOwnedTicketCount()).isOne();
        assertThat(orders.findUpcomingByUserId(seller, new OrderSearchFilter("Brno", null, null, null))).isEmpty();
    }

    private UUID sell(UUID owner, UUID purchaser, UUID ticketId) {
        var auction = service.create(owner, UUID.randomUUID(), new CreateAuctionRequest(ticketId, 1800L));
        var reservation = service.reserveBuyNow(purchaser, UUID.randomUUID(), auction.id());
        return service.pay(purchaser, UUID.randomUUID(), auction.id(), new AuctionPaymentRequest(reservation.buyNowReservationId())).buyerOrderId();
    }

    private void assertSummary(UUID orderId, UUID owner, OrderHistorySection section, int total, int owned) {
        var detail = orders.findByIdAsResponseForUser(orderId, owner).orElseThrow();
        assertThat(detail.historySection()).isEqualTo(section);
        assertThat(detail.totalTicketCount()).isEqualTo(total);
        assertThat(detail.ownedTicketCount()).isEqualTo(owned);
        assertThat(detail.transferredTicketCount()).isEqualTo(total - owned);
        assertThat(detail.tickets().stream().filter(t -> !t.transferred()).count()).isEqualTo(owned);
        var listed = orders.findByUserId(owner).stream().filter(o -> o.getId().equals(orderId)).findFirst().orElseThrow();
        assertThat(listed.getHistorySection()).isEqualTo(section);
        assertThat(listed.getTotalTicketCount()).isEqualTo(total);
        assertThat(listed.getOwnedTicketCount()).isEqualTo(owned);
        assertThat(listed.getTransferredTicketCount()).isEqualTo(total - owned);
    }
}

package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.repository.*;
import org.junit.jupiter.api.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;

class AdminAnalyticsPostgresTest extends AuctionPostgresFixture {
    AdminAnalyticsService analytics;
    LocalDate today;
    @BeforeEach void analyticsSetup() {
        analytics=proxy(new AdminAnalyticsService(new AdminAnalyticsRepository(dsl)),AdminAnalyticsService.class);
        today=dbNow().toInstant(ZoneOffset.UTC).atZone(ZoneId.of("Europe/Prague")).toLocalDate();
    }
    AdminAnalyticsResponse get() { return analytics.get(today.minusDays(6),today); }
    AuctionResponse buy(UUID who,UUID auction) {
        var r=service.reserveBuyNow(who,UUID.randomUUID(),auction);
        return service.pay(who,UUID.randomUUID(),auction,new AuctionPaymentRequest(r.buyNowReservationId()));
    }
    @Test void exactFinancialReceiptsSurviveRepeatedResalesAndEmptyOriginalOrder() {
        // Two primary tickets with unequal prices; both eventually leave the original order.
        UUID second=newTicket(new BigDecimal("123.45"));
        dsl.update(APP_ORDER).set(APP_ORDER.TOTAL_PRICE,new BigDecimal("623.45")).where(APP_ORDER.ID.eq(order)).execute();
        var first=create(300); buy(buyer,first.id());
        var resale=service.create(buyer,UUID.randomUUID(),new CreateAuctionRequest(ticket,300L));buy(other,resale.id());
        var low=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(second,300L));
        bid(other,low.id(),"120.11");past(low.id(),dbNow().minusMinutes(1));service.get(low.id(),other);
        service.pay(other,UUID.randomUUID(),low.id(),null);
        assertThat(dsl.selectFrom(TICKET).where(TICKET.ORDER_ID.eq(order)).fetch()).isEmpty();
        var a=get();
        assertThat(a.finance().primaryTurnover().value()).isEqualTo("623.45");
        assertThat(a.finance().secondaryTurnover().value()).isEqualTo("1870.11");
        assertThat(a.finance().buyNowTurnover().value()).isEqualTo("1750");
        assertThat(a.finance().commissionRevenue().value()).isEqualTo("250");
        assertThat(a.finance().sellerProceeds().value()).isEqualTo("1620.11");
        assertThat(a.kpis().ticketsSold().value()).isEqualTo("5");
        assertThat(a.ticketSales().stream().mapToLong(AdminAnalyticsResponse.TicketSales::primary).sum()).isEqualTo(2);
        assertThat(a.ticketSales().stream().mapToLong(AdminAnalyticsResponse.TicketSales::secondary).sum()).isEqualTo(3);
        assertThat(a.auctions().averageSalePrice().value()).isEqualTo("623.37");
        assertThat(a.auctions().averageMarkupPercent().value()).isEqualTo("49.1");
        assertThat(a.auctions().successRate().value()).isEqualTo("100");
        assertThat(a.events().popular()).singleElement().satisfies(e->{assertThat(e.primaryTickets()).isEqualTo(2);assertThat(e.secondarySales()).isEqualTo(3);});
        assertThat(a.finance().failedPayments().value()).isEqualTo("0");assertThat(a.finance().failedPayments().availability()).isEqualTo("PARTIAL");
    }
    @Test void financialTotalsPreserveSubCentCommissionPrecision() {
        var cheap=newTicket(new BigDecimal("9.99"));
        dsl.update(APP_ORDER).set(APP_ORDER.TOTAL_PRICE,new BigDecimal("509.99")).where(APP_ORDER.ID.eq(order)).execute();
        var a=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(cheap,300L));buy(buyer,a.id());
        var report=get();
        assertThat(report.finance().primaryTurnover().value()).isEqualTo("509.99");
        assertThat(report.finance().secondaryTurnover().value()).isEqualTo("17.4825");
        assertThat(report.finance().commissionRevenue().value()).isEqualTo("2.4975");
        assertThat(report.finance().sellerProceeds().value()).isEqualTo("14.985");
        assertThat(report.kpis().commissionRevenue().value()).isEqualTo("2.4975");
    }
    @Test void registrationsAndLoginsHaveHonestCoverageAndNoBackfill() {
        dsl.execute("update app_user set registered_at=null where id=?",seller);
        var users=new UserRepository(dsl); users.recordSuccessfulLogin(buyer);users.recordSuccessfulLogin(buyer);users.recordSuccessfulLogin(other);
        var a=get(); assertThat(a.users().unknownRegistrationDates()).isEqualTo(1);
        assertThat(a.users().newRegistrations().value()).isEqualTo("2");
        assertThat(a.users().newRegistrations().availability()).isEqualTo("PARTIAL");
        assertThat(a.users().active().value()).isEqualTo("2");assertThat(a.users().active().previousValue()).isNull();
        assertThat(a.users().total().availability()).isEqualTo("SNAPSHOT");assertThat(a.users().total().changePercent()).isNull();
        var past=analytics.get(today.minusDays(20),today.minusDays(10));
        assertThat(past.users().newRegistrations().value()).isNull();
        assertThat(past.registrations()).allMatch(r->r.count()==null&&!r.complete());
        // Complete observation and an actual prior-period baseline permit comparison.
        dsl.execute("update analytics_observation set started_at=?",AdminAnalyticsService.boundary(today.minusDays(30)));
        dsl.execute("update app_user set registered_at=? where id=?",AdminAnalyticsService.boundary(today.minusDays(8)),other);
        a=get();assertThat(a.users().newRegistrations().availability()).isEqualTo("COMPLETE");
        assertThat(a.users().newRegistrations().previousValue()).isEqualTo("1");assertThat(a.users().newRegistrations().changePercent()).isEqualTo("0");
    }
    @Test void inclusivePragueDatesUseRealUtcDstBoundariesAndDoNotCountResaleOrdersAsPrimary() {
        LocalDate day=LocalDate.of(2026,3,29);LocalDateTime start=AdminAnalyticsService.boundary(day),end=AdminAnalyticsService.boundary(day.plusDays(1));
        assertThat(Duration.between(start,end)).isEqualTo(Duration.ofHours(23));
        dsl.update(APP_ORDER).set(APP_ORDER.CREATED_AT,start).where(APP_ORDER.ID.eq(order)).execute();
        assertThat(analytics.get(day,day).kpis().ticketsSold().value()).isEqualTo("1");
        dsl.update(APP_ORDER).set(APP_ORDER.CREATED_AT,end.minusNanos(1000)).where(APP_ORDER.ID.eq(order)).execute();
        assertThat(analytics.get(day,day).finance().primaryTurnover().value()).isEqualTo("500");
        dsl.update(APP_ORDER).set(APP_ORDER.CREATED_AT,end).where(APP_ORDER.ID.eq(order)).execute();
        assertThat(analytics.get(day,day).kpis().ticketsSold().value()).isEqualTo("0");
        assertThat(Duration.between(AdminAnalyticsService.boundary(LocalDate.of(2026,10,25)),AdminAnalyticsService.boundary(LocalDate.of(2026,10,26)))).isEqualTo(Duration.ofHours(25));
    }
    @Test void everyStatusEmptyDenominatorsWaitingDemandAndSoldOutUseDistinctOfferedSeats() {
        dsl.execute("insert into offer_seat(offer_id,seat_id) select offer_id,seat_id from ticket where id=?",ticket);
        dsl.execute("update activity set date=? where id=?",today,activity);
        dsl.execute("insert into waiting_list_subscription(user_id,activity_id,status,joined_at,updated_at) values(?,?,'LEFT',?,?)",buyer,activity,dbNow(),dbNow());
        // No auctions: no average or fabricated success rate; all persisted enum states are represented.
        var a=get();assertThat(a.auctions().statuses()).hasSize(7).allMatch(s->s.count()==0);
        assertThat(a.auctions().averageBids().value()).isNull();assertThat(a.auctions().successRate().value()).isNull();
        assertThat(a.events().soldOut().value()).isEqualTo("1");assertThat(a.events().averageOccupancy().value()).isEqualTo("100");
        assertThat(a.events().waitingListDemand().value()).isEqualTo("1");
        dsl.execute("update activity set cancelled_at=? where id=?",dbNow(),activity);
        assertThat(get().events().soldOut().value()).isEqualTo("0");assertThat(get().events().averageOccupancy().value()).isNull();
    }
    @Test void cohortsCoverAllStatesAndIncidentsAreSeparateFromFailedAttempts() {
        var active=create(300);
        var cancelled=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(newTicket(new BigDecimal("100")),300L));service.cancel(seller,UUID.randomUUID(),cancelled.id());
        var expired=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(newTicket(new BigDecimal("200")),300L));past(expired.id(),dbNow().minusMinutes(1));service.get(expired.id(),null);
        var awaiting=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(newTicket(new BigDecimal("300")),300L));bid(buyer,awaiting.id(),"270");past(awaiting.id(),dbNow().minusMinutes(1));service.get(awaiting.id(),buyer);
        var unpaid=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(newTicket(new BigDecimal("400")),300L));bid(buyer,unpaid.id(),"360");past(unpaid.id(),dbNow().minusMinutes(70));service.get(unpaid.id(),buyer);
        var pending=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(newTicket(new BigDecimal("600")),300L));service.reserveBuyNow(buyer,UUID.randomUUID(),pending.id());
        var complete=service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(newTicket(new BigDecimal("700")),300L));buy(buyer,complete.id());
        dsl.execute("insert into auction_payment_incident(auction_id,buyer_id,confirmed_at,reason) values(?,?,?,'SYSTEM_PAYMENT_PROCESSING_FAILURE')",awaiting.id(),buyer,dbNow());
        var a=get();assertThat(a.auctions().statuses()).allMatch(s->s.count()==1);
        assertThat(a.auctions().total().value()).isEqualTo("7");assertThat(a.auctions().successRate().value()).isEqualTo("25");
        assertThat(a.auctions().averageBids().value()).isEqualTo("0.29");assertThat(a.finance().confirmedPaymentIncidents().value()).isEqualTo("1");
        assertThat(a.finance().failedPayments().value()).isEqualTo("1");assertThat(a.kpis().activeAuctions().value()).isEqualTo("1");
    }
    @Test void confirmedFailedLocalPayCaseSurvivesSuccessfulRetryAndDoesNotCountBusinessErrors() {
        var a=create(300);bid(buyer,a.id(),"450");past(a.id(),dbNow().minusMinutes(1));service.get(a.id(),buyer);
        var commands=new AuctionPaymentCommands(service,dsl,manager);
        assertCode(()->commands.pay(other,UUID.randomUUID(),a.id(),null),"AUCTION_NOT_FOUND");
        assertThat(get().finance().failedPayments().value()).isEqualTo("0");
        dsl.execute("create function reject_analytics_pay() returns trigger language plpgsql as $$ begin raise exception 'isolated failure';end $$");
        dsl.execute("create trigger reject_analytics_pay before insert on app_order for each row execute function reject_analytics_pay()");
        for(int i=0;i<2;i++)assertThatThrownBy(()->commands.pay(buyer,UUID.randomUUID(),a.id(),null)).isInstanceOf(RuntimeException.class);
        assertThat(get().finance().failedPayments().value()).isEqualTo("1");
        dsl.execute("drop trigger reject_analytics_pay on app_order");commands.pay(buyer,UUID.randomUUID(),a.id(),null);
        var result=get();assertThat(result.finance().failedPayments().value()).isEqualTo("1");
        assertThat(result.finance().failedPayments().availability()).isEqualTo("PARTIAL");
        assertThat(result.finance().secondaryTurnover().value()).isEqualTo("450");
    }
    @Test void overdueStatusesAreProjectedWithoutMutatingAuctionRows() {
        var a=create(300);bid(buyer,a.id(),"450");past(a.id(),dbNow().minusMinutes(90));
        var result=get();
        assertThat(result.kpis().activeAuctions().value()).isEqualTo("0");
        assertThat(result.auctions().unpaid().value()).isEqualTo("1");
        assertThat(result.auctions().statuses()).anyMatch(x->x.status().equals("PAYMENT_EXPIRED")&&x.count()==1);
        assertThat(dsl.selectFrom(AUCTION).where(AUCTION.ID.eq(a.id())).fetchSingle().getStatus()).isEqualTo("ACTIVE");
    }
    @Test void entirelyEmptyDatabaseHasReliableZerosButNoAveragesOrObservedHistoricalZero() {
        dsl.execute("delete from ticket");dsl.execute("delete from app_order");dsl.execute("delete from offer");dsl.execute("delete from activity");dsl.execute("delete from app_user");
        var a=get();assertThat(a.users().total().value()).isEqualTo("0");assertThat(a.finance().primaryTurnover().value()).isEqualTo("0");
        assertThat(a.kpis().ticketsSold().changePercent()).isNull();assertThat(a.events().popular()).isEmpty();assertThat(a.auctions().averageMarkupPercent().value()).isNull();
        assertThat(a.ticketSales()).hasSize(7).allMatch(p->p.primary()==0&&p.secondary()==0);
    }
}

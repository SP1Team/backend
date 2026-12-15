package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.AdminAnalyticsResponse;
import cz.fit.cvut.seatlock.dto.AdminAnalyticsResponse.*;
import cz.fit.cvut.seatlock.exception.AdminUserException;
import cz.fit.cvut.seatlock.repository.AdminAnalyticsRepository;
import lombok.RequiredArgsConstructor;
import org.jooq.Record;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class AdminAnalyticsService {
    private final AdminAnalyticsRepository repository;
    private static final ZoneId ZONE = ZoneId.of("Europe/Prague");
    private static final String COHORT = "Auctions created in the selected dates; current server-projected state.";

    public AdminAnalyticsResponse get(LocalDate from, LocalDate to) {
        LocalDateTime now = repository.now();
        LocalDate today = now.toInstant(ZoneOffset.UTC).atZone(ZONE).toLocalDate();
        Range range = range(from,to,today);
        LocalDateTime start = boundary(range.from()), end = boundary(range.to().plusDays(1));
        LocalDateTime previousStart = boundary(range.previousFrom()), previousEnd = start;
        LocalDateTime tracking = repository.trackingSince();
        Record users = repository.users(start,end,range.from(),range.to());
        Record oldUsers = repository.users(previousStart,previousEnd,range.previousFrom(),range.previousTo());
        Record sales = repository.sales(start,end), oldSales = repository.sales(previousStart,previousEnd);
        Record auctions = repository.auctions(start,end,now), oldAuctions = repository.auctions(previousStart,previousEnd,now);
        Record events = repository.eventSummary(range.from(),range.to(),start,end);
        Record oldEvents = repository.eventSummary(range.previousFrom(),range.previousTo(),previousStart,previousEnd);
        Metric total = snapshot(users,"total","Current existing accounts across all roles; no historical population snapshot.");
        Metric activeAuctions = new Metric(Long.toString(repository.activeAuctions(now)),null,null,"SNAPSHOT",
                "Current auctions with server-projected ACTIVE status, across all creation dates.");
        Metric tickets = metric(decimal(sales,"primary_count").add(decimal(sales,"secondary_count")),
                decimal(oldSales,"primary_count").add(decimal(oldSales,"secondary_count")),"COMPLETE",
                "Paid primary ticket transactions plus each paid resale receipt once; not distinct ticket IDs.");
        Metric commission = pair(sales,oldSales,"commission","Persisted secondary-sale commission allocation; not external bank settlement.");
        Users userSection = new Users(total, observed(users,oldUsers,"registrations",start,end,previousStart,tracking,
                "Recorded registration dates only; existing unknown dates are never backfilled."),
                observed(users,oldUsers,"active",start,end,previousStart,tracking,
                        "Distinct accounts with successful credential login; existing-token browsing is not observed activity."),
                snapshot(users,"blocked","Current BANNED accounts across all roles; not bans issued during the selected period."),users.get("unknown",Long.class));
        Events eventSection = new Events(repository.popular(start,end),repository.rankings(start,end,false),repository.rankings(start,end,true),
                pair(events,oldEvents,"occupancy","Mean event occupancy in percent; events scheduled in selected dates, non-cancelled, nonempty distinct offer-seat pools, current SOLD seats."),
                pair(events,oldEvents,"sold_out","Events scheduled in selected dates with all distinct offered seats currently SOLD; excludes cancelled and empty pools."),
                pair(events,oldEvents,"waiting","Subscriptions whose latest join date falls in selected dates; all current states, rejoining overwrites earlier join history."));
        Auctions auctionSection = new Auctions(pair(auctions,oldAuctions,"total",COHORT),pair(auctions,oldAuctions,"active",COHORT),
                pair(auctions,oldAuctions,"completed",COHORT+" COMPLETED with immutable paid receipt."),
                pair(auctions,oldAuctions,"unpaid",COHORT+" PAYMENT_EXPIRED; pending payment is separate in distribution."),
                pair(auctions,oldAuctions,"no_bids",COHORT+" EXPIRED without bids."),pair(auctions,oldAuctions,"cancelled",COHORT),
                pair(auctions,oldAuctions,"buy_now",COHORT+" Paid BUY_NOW receipts, not reservations."),
                pair(auctions,oldAuctions,"average_bids",COHORT+" Mean persisted manual and automatic bids, including zero-bid auctions."),
                pair(auctions,oldAuctions,"average_sale_price",COHORT+" Mean paid sale amount, CZK."),
                pair(auctions,oldAuctions,"average_markup",COHORT+" Mean individual percentage markup against original_price; original_price=0 excluded."),
                pair(auctions,oldAuctions,"average_hours",COHORT+" Terminal auctions; elapsed creation-to-completion hours (payment time for paid sales, close time for expired auctions)."),
                pair(auctions,oldAuctions,"success_rate",COHORT+" Paid COMPLETED / all terminal auctions, percent; pending states excluded."),repository.statuses(start,end,now));
        Finance finance = new Finance(pair(sales,oldSales,"primary_turnover","PAID non-resale orders by created_at, including orders whose tickets were all resold."),
                pair(sales,oldSales,"secondary_turnover","Each immutable sale receipt once by paid_at; includes Buy Now."),
                pair(sales,oldSales,"buy_now_turnover","Subset of secondary turnover, never add again to total turnover."),commission,
                pair(sales,oldSales,"seller_proceeds","Receipt seller allocations, not confirmed external payouts; no payment provider exists."),
                metric(decimal(sales,"incidents"),decimal(oldSales,"incidents"),"PARTIAL",
                        "Confirmed failed local payments: distinct auction/buyer cases of server-processing failure during ordinary winning-bid Pay, retained after successful retry. Repeated attempts per case, Buy Now failures and total database outages are not counted. Excludes expiry and business/access errors. Same cases as confirmedPaymentIncidents; do not add twice."),
                pair(sales,oldSales,"incidents","Persisted confirmed server-processing incidents only; not all failed payments or bank declines."));
        Map<LocalDate,TicketSales> daily = repository.ticketSales(start,end).stream().collect(Collectors.toMap(TicketSales::date,Function.identity()));
        Map<LocalDate,Long> registrations = repository.registrations(start,end);
        List<TicketSales> ticketSeries = new ArrayList<>(); List<Registrations> registrationSeries = new ArrayList<>();
        for (LocalDate day=range.from(); !day.isAfter(range.to()); day=day.plusDays(1)) {
            ticketSeries.add(daily.getOrDefault(day,new TicketSales(day,0,0)));
            boolean complete = !boundary(day).isBefore(tracking);
            Long count = !boundary(day.plusDays(1)).isAfter(tracking) ? null : registrations.getOrDefault(day,0L);
            registrationSeries.add(new Registrations(day,count,complete));
        }
        return new AdminAnalyticsResponse(range,now.toInstant(ZoneOffset.UTC),tracking.toInstant(ZoneOffset.UTC),"CZK",
                new Kpis(total,tickets,activeAuctions,commission),userSection,eventSection,auctionSection,finance,ticketSeries,registrationSeries,DEFINITIONS);
    }

    static Range range(LocalDate from,LocalDate to,LocalDate today) {
        if (from==null && to==null) { to=today; from=today.minusDays(29); }
        if (from==null || to==null || from.isAfter(to) || from.isBefore(LocalDate.of(1900,1,1)) || to.isAfter(today)
                || ChronoUnit.DAYS.between(from,to)>=366)
            throw new AdminUserException(HttpStatus.BAD_REQUEST,"INVALID_ANALYTICS_RANGE","Supply both dates, from 1900 onward, ordered and not in the future; maximum 366 inclusive days.");
        long length=ChronoUnit.DAYS.between(from,to)+1;
        return new Range(from,to,from.minusDays(length),from.minusDays(1),ZONE.getId());
    }
    static LocalDateTime boundary(LocalDate date) { return LocalDateTime.ofInstant(date.atStartOfDay(ZONE).toInstant(),ZoneOffset.UTC); }
    private static BigDecimal decimal(Record record,String field) { return record.get(field,BigDecimal.class); }
    private static Metric pair(Record current,Record previous,String field,String note) {
        BigDecimal value=decimal(current,field), baseline=decimal(previous,field);
        if (Set.of("occupancy","average_bids","average_sale_price","average_markup","average_hours","success_rate").contains(field)) {
            if (value!=null) value=value.setScale(2,RoundingMode.HALF_UP);
            if (baseline!=null) baseline=baseline.setScale(2,RoundingMode.HALF_UP);
        }
        return metric(value,baseline,"COMPLETE",note);
    }
    private static Metric snapshot(Record current,String field,String note) { return metric(decimal(current,field),null,"SNAPSHOT",note); }
    private static Metric observed(Record current,Record previous,String field,LocalDateTime start,LocalDateTime end,
                                   LocalDateTime previousStart,LocalDateTime tracking,String note) {
        if (!end.isAfter(tracking)) return new Metric(null,null,null,"UNAVAILABLE",note+" Selected dates precede observation.");
        boolean complete=!start.isBefore(tracking);
        return metric(decimal(current,field),!previousStart.isBefore(tracking) ? decimal(previous,field) : null,
                complete ? "COMPLETE" : "PARTIAL",note+(complete ? "" : " The period includes unobserved history; value is the observed lower bound."));
    }
    private static Metric metric(BigDecimal value,BigDecimal previous,String availability,String note) {
        BigDecimal change = value!=null && previous!=null && previous.signum()!=0
                ? value.subtract(previous).multiply(BigDecimal.valueOf(100)).divide(previous,2,RoundingMode.HALF_UP) : null;
        return new Metric(string(value),string(previous),string(change),availability,note);
    }
    private static String string(BigDecimal value) { return value==null ? null : value.stripTrailingZeros().toPlainString(); }
    private static final List<String> DEFINITIONS = List.of(
            "Europe/Prague inclusive dates; previous period has the same number of calendar days. DST boundaries are converted to UTC independently.",
            "Counts and monetary amounts are decimal strings; CZK. Null means no reliable value or an empty denominator, never an invented zero.",
            "Comparisons use the preceding full calendar interval. Today may be incomplete; historical cohort states are evaluated now, not reconstructed past snapshots.",
            "Total users, blocked users and headline active auctions are current snapshots and have no historical percentage change.",
            "Registration and successful credential-login observation starts at trackingSince. Unknown existing registration dates remain unknown; token reuse does not count as a login. Registration/login series describe currently existing accounts; deleting an account removes its dated observations.",
            "Primary sales exclude every resale buyer order. Original paid orders remain counted after ownership transfers. Primary ticket membership unions current and immutable historical membership without duplicates.",
            "Tickets Sold counts transactions: primary tickets plus actual resale receipts. Multiple genuine sales of the same ticket count separately; duplicate membership never does.",
            "Buy Now is included in secondary turnover. Platform commission is an allocation within that turnover; seller proceeds are not external payout confirmations. Payments are local simulated operations.",
            "Failed local payments counts confirmed ordinary-win Pay failure cases per auction/buyer, even after successful retry. Coverage is partial: repeated attempts, Buy Now failures and database outages may be missing. confirmedPaymentIncidents is the same count, not an additional category. No external gateway exists.",
            "Auction statistics and status distribution use auctions created in the period and current server-projected state. Success denominator is terminal auctions only; average markup excludes zero original prices.",
            "Event popularity uses primary sales in selected dates. Occupancy uses events scheduled in those dates and current SOLD seats divided by distinct offered seats, excluding cancellations and zero pools.",
            "Waiting List demand counts the latest recorded subscription join, including inactive subscriptions; repeated earlier joins are not retained.",
            "Legacy primary order timestamps lack timezone provenance (previously JVM-local time). New primary checkouts and all auction receipts use UTC; old timestamps cannot be reliably repaired.");
}

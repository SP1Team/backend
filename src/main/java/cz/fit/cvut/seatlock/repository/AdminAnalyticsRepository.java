package cz.fit.cvut.seatlock.repository;

import cz.fit.cvut.seatlock.dto.AdminAnalyticsResponse.*;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Fixed set of aggregate queries: never loads account identities or performs per-event queries. */
@Repository
@RequiredArgsConstructor
public class AdminAnalyticsRepository {
    private final DSLContext dsl;
    private static final String PRIMARY = """
        with membership as (
          select order_id,ticket_id from order_ticket_history union select order_id,id from ticket
        ), primary_orders as (
          select o.* from app_order o where o.status='PAID'
          and not exists(select 1 from auction_sale s where s.buyer_order_id=o.id)
        ), primary_tickets as (
          select m.ticket_id,o.created_at from membership m join primary_orders o on o.id=m.order_id
        )
        """;
    public LocalDateTime trackingSince() {
        return dsl.fetchSingle("select started_at from analytics_observation where id=1").get(0, LocalDateTime.class);
    }
    public LocalDateTime now() {
        return dsl.fetchSingle("select timezone('UTC',transaction_timestamp())").get(0, LocalDateTime.class);
    }
    public Record users(LocalDateTime start, LocalDateTime end, LocalDate from, LocalDate to) {
        return dsl.fetchSingle("""
            select count(*) as total,count(*) filter(where account_status='BANNED') as blocked,
              count(*) filter(where registered_at is null) as unknown,
              count(*) filter(where registered_at>=? and registered_at<?) as registrations,
              (select count(distinct user_id) from user_login_day where login_date>=? and login_date<=?) as active
            from app_user
            """, start,end,from,to);
    }
    private String projectedAuctions(LocalDateTime now) {
        return dsl.select(cz.fit.cvut.seatlock.generated.Tables.AUCTION.asterisk())
                .select(AuctionRepository.effectiveStatus(now).as("analytics_status"))
                .from(cz.fit.cvut.seatlock.generated.Tables.AUCTION).getSQL(org.jooq.conf.ParamType.INLINED);
    }
    public long activeAuctions(LocalDateTime now) {
        return dsl.fetchSingle("select count(*) from ("+projectedAuctions(now)+") a where analytics_status='ACTIVE'").get(0,Long.class);
    }
    public Record sales(LocalDateTime start, LocalDateTime end) {
        return dsl.fetchSingle(PRIMARY + """
            select (select count(*) from primary_tickets where created_at>=? and created_at<?) as primary_count,
              (select coalesce(sum(total_price),0) from primary_orders where created_at>=? and created_at<?) as primary_turnover,
              count(*) as secondary_count,coalesce(sum(amount),0) as secondary_turnover,
              coalesce(sum(amount) filter(where method='BUY_NOW'),0) as buy_now_turnover,
              coalesce(sum(commission),0) as commission,coalesce(sum(seller_amount),0) as seller_proceeds,
              (select count(*) from auction_payment_incident where confirmed_at>=? and confirmed_at<?) as incidents
            from auction_sale where paid_at>=? and paid_at<?
            """,start,end,start,end,start,end,start,end);
    }
    public List<TicketSales> ticketSales(LocalDateTime start, LocalDateTime end) {
        return dsl.fetch(PRIMARY + """
            select day,sum(p)::bigint as p,sum(s)::bigint as s from (
              select ((created_at at time zone 'UTC') at time zone 'Europe/Prague')::date as day,count(*) as p,0::bigint as s
              from primary_tickets where created_at>=? and created_at<? group by day
              union all
              select ((paid_at at time zone 'UTC') at time zone 'Europe/Prague')::date as day,0::bigint,count(*)
              from auction_sale where paid_at>=? and paid_at<? group by day
            ) x group by day order by day
            """,start,end,start,end).map(r -> new TicketSales(r.get("day",LocalDate.class),r.get("p",Long.class),r.get("s",Long.class)));
    }
    public Map<LocalDate,Long> registrations(LocalDateTime start, LocalDateTime end) {
        Map<LocalDate,Long> result = new HashMap<>();
        dsl.fetch("""
            select ((registered_at at time zone 'UTC') at time zone 'Europe/Prague')::date as day,count(*) as n
            from app_user where registered_at>=? and registered_at<? group by day
            """,start,end).forEach(r -> result.put(r.get("day",LocalDate.class),r.get("n",Long.class)));
        return result;
    }
    public Record auctions(LocalDateTime start, LocalDateTime end, LocalDateTime now) {
        return dsl.fetchSingle("""
            with projected as ("""+projectedAuctions(now)+"""
              ), bid_counts as (select auction_id,count(*) as n from auction_bid group by auction_id),
              cohort as (select a.*,coalesce(b.n,0) as bids from projected a left join bid_counts b on b.auction_id=a.id
              where a.created_at>=? and a.created_at<?)
            select count(*) as total,count(*) filter(where a.analytics_status='ACTIVE') as active,
              count(*) filter(where a.analytics_status='COMPLETED' and s.auction_id is not null) as completed,
              count(*) filter(where a.analytics_status='PAYMENT_EXPIRED') as unpaid,
              count(*) filter(where a.analytics_status='EXPIRED') as no_bids,count(*) filter(where a.analytics_status='CANCELLED') as cancelled,
              count(*) filter(where s.method='BUY_NOW') as buy_now,avg(a.bids) as average_bids,avg(s.amount) as average_sale_price,
              avg((s.amount-a.original_price)/nullif(a.original_price,0)*100) as average_markup,
              avg(extract(epoch from (coalesce(a.completed_at,a.ends_at)-a.created_at))/3600) filter(where a.analytics_status in ('COMPLETED','EXPIRED','CANCELLED','PAYMENT_EXPIRED')) as average_hours,
              count(*) filter(where a.analytics_status='COMPLETED' and s.auction_id is not null)*100::numeric /
                nullif(count(*) filter(where a.analytics_status in ('COMPLETED','EXPIRED','CANCELLED','PAYMENT_EXPIRED')),0) as success_rate
            from cohort a left join auction_sale s on s.auction_id=a.id
            """,start,end);
    }
    public List<AuctionStatusCount> statuses(LocalDateTime start,LocalDateTime end,LocalDateTime now) {
        Map<String,Long> counts = new HashMap<>();
        dsl.fetch("select analytics_status as status,count(*) as n from ("+projectedAuctions(now)+") a where created_at>=? and created_at<? group by analytics_status",start,end)
                .forEach(r -> counts.put(r.get("status",String.class),r.get("n",Long.class)));
        return Arrays.stream(cz.fit.cvut.seatlock.domain.enums.AuctionStatus.values())
                .map(s -> new AuctionStatusCount(s.name(),counts.getOrDefault(s.name(),0L))).toList();
    }
    public Record eventSummary(LocalDate from,LocalDate to,LocalDateTime start,LocalDateTime end) {
        return dsl.fetchSingle("""
            with pools as (select a.id,count(distinct os.seat_id) as capacity,
              count(distinct os.seat_id) filter(where exists(select 1 from ticket t join offer ot on ot.id=t.offer_id
                where ot.activity_id=a.id and t.seat_id=os.seat_id and t.status='SOLD')) as sold
              from activity a join offer o on o.activity_id=a.id join offer_seat os on os.offer_id=o.id
              where a.date>=? and a.date<=? and a.cancelled_at is null group by a.id)
            select avg(sold*100::numeric/nullif(capacity,0)) as occupancy,
              count(*) filter(where capacity>0 and sold=capacity) as sold_out,
              (select count(*) from waiting_list_subscription where joined_at>=? and joined_at<?) as waiting
            from pools
            """,from,to,start,end);
    }
    public List<PopularEvent> popular(LocalDateTime start,LocalDateTime end) {
        return dsl.fetch(PRIMARY + """
            , p as (select o.activity_id,count(*) as n from primary_tickets pt join ticket t on t.id=pt.ticket_id
                join offer o on o.id=t.offer_id where pt.created_at>=? and pt.created_at<? group by o.activity_id),
              s as (select o.activity_id,count(*) as n from auction_sale s join ticket t on t.id=s.ticket_id
                join offer o on o.id=t.offer_id where s.paid_at>=? and s.paid_at<? group by o.activity_id),
              w as (select activity_id,count(*) as n from waiting_list_subscription where joined_at>=? and joined_at<? group by activity_id)
            select a.id,a.name,coalesce(p.n,0) as primary_count,coalesce(s.n,0) as secondary_count,coalesce(w.n,0) as waiting
              from activity a left join p on p.activity_id=a.id left join s on s.activity_id=a.id left join w on w.activity_id=a.id
              where coalesce(p.n,0)+coalesce(s.n,0)+coalesce(w.n,0)>0
              order by primary_count desc,secondary_count desc,waiting desc,a.id limit 10
            """,start,end,start,end,start,end).map(r -> new PopularEvent(r.get("id",UUID.class),r.get("name",String.class),
                r.get("primary_count",Long.class),r.get("secondary_count",Long.class),r.get("waiting",Long.class)));
    }
    public List<Ranking> rankings(LocalDateTime start,LocalDateTime end,boolean cities) {
        // Both grouping expressions are constants; no caller-provided SQL is interpolated.
        String expression = cities ? "h.city" : "c.name";
        return dsl.fetch(PRIMARY + "select " + expression + " as name,count(*) as n from primary_tickets pt " +
            "join ticket t on t.id=pt.ticket_id join offer o on o.id=t.offer_id join activity a on a.id=o.activity_id " +
            "join hall h on h.id=a.hall_id join activity_category c on c.id=a.activity_category_id " +
            "where pt.created_at>=? and pt.created_at<? group by " + expression + " order by n desc,name limit 10",start,end)
                .map(r -> new Ranking(r.get("name",String.class),r.get("n",Long.class)));
    }
}

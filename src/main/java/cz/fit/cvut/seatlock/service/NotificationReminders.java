package cz.fit.cvut.seatlock.service;

import org.jooq.DSLContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.List;
import java.util.UUID;
import static cz.fit.cvut.seatlock.generated.Tables.*;

@Service
public class NotificationReminders {
    private final DSLContext dsl;
    @Value("${seatlock.notifications.event-reminder-hours:24}")
    private int eventHours=24;
    @Value("${seatlock.notifications.auction-ending-minutes:10}")
    private int endingMinutes=10;
    @Value("${seatlock.notifications.payment-expiring-minutes:10}")
    private int paymentMinutes=10;
    public NotificationReminders(DSLContext dsl) { this.dsl=dsl; }
    @jakarta.annotation.PostConstruct
    void validate() { if(eventHours<1) throw new IllegalArgumentException("Event reminder hours must be positive"); }
    public List<UUID> auctionCandidates() {
        return dsl.fetch("""
                select a.id from auction a where
                (a.status='ACTIVE' and a.ends_at>timezone('UTC',clock_timestamp())
                 and a.ends_at<=timezone('UTC',clock_timestamp())+(? * interval '1 minute')
                 and exists(select 1 from (select user_id from auction_bid where auction_id=a.id union select user_id from auto_bid where auction_id=a.id) p
                   where not exists(select 1 from auction_notification n where n.auction_id=a.id and n.user_id=p.user_id and n.type='AUCTION_ENDING_SOON')))
                or (a.status='AWAITING_PAYMENT' and a.payment_deadline>timezone('UTC',clock_timestamp())
                 and a.payment_deadline<=timezone('UTC',clock_timestamp())+(? * interval '1 minute')
                 and not exists(select 1 from auction_notification n where n.auction_id=a.id and n.user_id=a.winner_id and n.type='PAYMENT_EXPIRING_SOON'))
                order by a.id limit 200
                """,endingMinutes,paymentMinutes).getValues(0,UUID.class);
    }
    public List<UUID> ticketCandidates() {
        return dsl.fetch("""
                select t.id from ticket t join app_order o on o.id=t.order_id join offer f on f.id=t.offer_id
                join activity a on a.id=f.activity_id
                where t.status='SOLD' and o.status='PAID' and a.cancelled_at is null
                and ((a.date+a.start_time) at time zone 'Europe/Prague')>clock_timestamp()
                and ((a.date+a.start_time) at time zone 'Europe/Prague')<=clock_timestamp()+(? * interval '1 hour')
                and not exists(select 1 from notification n where n.user_id=o.user_id
                and n.dedupe_key='event:'||t.id||':'||o.id||':'||a.date||':'||a.start_time)
                order by t.id limit 200
                """,eventHours).getValues(0,UUID.class);
    }
    @Transactional
    public void remindTicket(UUID id) {
        // Match checkout's ticket -> order -> event lock order. Re-read ownership after waiting.
        var ticket=dsl.selectFrom(TICKET).where(TICKET.ID.eq(id)).forUpdate().skipLocked().fetchOne();
        if(ticket==null || !"SOLD".equals(ticket.getStatus()) || ticket.getOrderId()==null) return;
        var order=dsl.selectFrom(APP_ORDER).where(APP_ORDER.ID.eq(ticket.getOrderId())).forUpdate().fetchSingle();
        if(!"PAID".equals(order.getStatus())) return;
        var event=dsl.select(ACTIVITY.ID,ACTIVITY.NAME,ACTIVITY.DATE,ACTIVITY.START_TIME,ACTIVITY.CANCELLED_AT)
                .from(OFFER).join(ACTIVITY).on(OFFER.ACTIVITY_ID.eq(ACTIVITY.ID))
                .where(OFFER.ID.eq(ticket.getOfferId())).forUpdate().of(ACTIVITY).fetchSingle();
        var now=dsl.fetchOne("select timezone('UTC',clock_timestamp())").get(0,LocalDateTime.class);
        Instant starts=LocalDateTime.of(event.get(ACTIVITY.DATE),event.get(ACTIVITY.START_TIME)).atZone(ZoneId.of("Europe/Prague")).toInstant();
        if(event.get(ACTIVITY.CANCELLED_AT)!=null || !starts.isAfter(now.toInstant(ZoneOffset.UTC))
                || starts.isAfter(now.toInstant(ZoneOffset.UTC).plus(Duration.ofHours(eventHours)))) return;
        String key=dsl.fetchOne("select 'event:'||?::uuid||':'||?::uuid||':'||?::date||':'||?::time",id,order.getId(),event.get(ACTIVITY.DATE),event.get(ACTIVITY.START_TIME)).get(0,String.class);
        NotificationPublisher.publish(dsl,order.getUserId(),key,"EVENT_REMINDER","Your event is approaching",
                "Your event is approaching. Check your ticket and event details.","TICKET",id,"/my-orders/"+order.getId(),now);
    }
}

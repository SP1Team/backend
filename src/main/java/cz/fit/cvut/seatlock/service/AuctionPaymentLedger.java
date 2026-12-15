package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.Auction;
import cz.fit.cvut.seatlock.dto.*;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;
import static cz.fit.cvut.seatlock.generated.Tables.*;

/** Persisted local receipts, eligibility and addressed notifications; caller owns the transaction. */
final class AuctionPaymentLedger {
    private final DSLContext dsl;
    AuctionPaymentLedger(DSLContext dsl) { this.dsl = dsl; }
    record Reservation(UUID buyer, UUID token, LocalDateTime expires) {}
    record Sale(UUID buyer, UUID order, BigDecimal amount, BigDecimal sellerAmount, BigDecimal commission, LocalDateTime paidAt) {}
    Reservation reservation(UUID auction) {
        return dsl.fetchOptional("select buyer_id,token,expires_at from auction_reservation where auction_id=?", auction)
                .map(r -> new Reservation(r.get(0, UUID.class), r.get(1, UUID.class), r.get(2, LocalDateTime.class))).orElse(null);
    }
    Sale sale(UUID auction) {
        return dsl.fetchOptional("select buyer_id,buyer_order_id,amount,seller_amount,commission,paid_at from auction_sale where auction_id=?", auction)
                .map(r -> new Sale(r.get(0, UUID.class), r.get(1, UUID.class), r.get(2, BigDecimal.class), r.get(3, BigDecimal.class), r.get(4, BigDecimal.class), r.get(5, LocalDateTime.class))).orElse(null);
    }
    void reserve(UUID id, UUID buyer, UUID token, LocalDateTime now, LocalDateTime expires) {
        dsl.execute("insert into auction_reservation(auction_id,buyer_id,token,created_at,expires_at) values(?,?,?,?,?)", id,buyer,token,now,expires);
    }
    void release(UUID id) { dsl.execute("delete from auction_reservation where auction_id=?", id); }
    LocalDateTime restriction(UUID user, LocalDateTime now) {
        if (user == null) return null;
        return dsl.fetchOne("select max(ends_at) from auction_restriction where user_id=? and ends_at>? and not exists(select 1 from auction_restriction_reversal x where x.restriction_id=auction_restriction.id)", user,now).get(0,LocalDateTime.class);
    }
    AuctionEligibility eligibility(UUID user, LocalDateTime now, int threshold, int days) {
        Integer count = dsl.fetchOne("select count(*) from auction_violation v where user_id=? and not exists(select 1 from auction_payment_incident i where i.auction_id=v.auction_id and i.buyer_id=v.user_id) and occurred_at >= coalesce((select max(ends_at) from auction_restriction where user_id=? and ends_at<=? and not exists(select 1 from auction_restriction_reversal x where x.restriction_id=auction_restriction.id)), timestamp '1970-01-01')",user,user,now).get(0,Integer.class);
        return new AuctionEligibility(count,threshold,days,instant(restriction(user,now)),instant(now));
    }
    void expired(Auction a, LocalDateTime now, int threshold, int days) {
        notify(a.getSeller().getId(),a.getId(),"PAYMENT_EXPIRED","The payment deadline expired. You may list the ticket again.",now);
        notify(a.getWinner().getId(),a.getId(),"PAYMENT_EXPIRED","Your payment deadline has expired.",now);
        UUID user = a.getWinner().getId();
        dsl.select(APP_USER.ID).from(APP_USER).where(APP_USER.ID.eq(user)).forNoKeyUpdate().fetchSingle();
        if (dsl.fetchExists(DSL.table("auction_payment_incident"), DSL.field("auction_id").eq(a.getId()).and(DSL.field("buyer_id").eq(user)))) return;
        int inserted = dsl.execute("insert into auction_violation(auction_id,user_id,occurred_at,reason) values(?,?,?,'UNPAID_WIN') on conflict do nothing",a.getId(),user,a.getPaymentDeadline());
        if (inserted == 0) return;
        notify(user,a.getId(),"AUCTION_VIOLATION","An unpaid auction win was recorded as a violation.",now);
        if (restriction(user,now) != null) return;
        if (eligibility(user,now,threshold,days).unpaidWins() >= threshold) {
            dsl.execute("insert into auction_restriction(id,user_id,started_at,ends_at,reason) values(?,?,?,?,'UNPAID_WINS_THRESHOLD')",UUID.randomUUID(),user,now,now.plusDays(days));
            notify(user,a.getId(),"AUCTION_RESTRICTED","Auction participation is temporarily restricted after unpaid wins.",now);
        }
    }
    void reconcileRestriction(UUID user,UUID auction,LocalDateTime now,int threshold,int days) {
        if (eligibility(user,now,threshold,days).unpaidWins() >= threshold) return;
        int reversed = dsl.execute("insert into auction_restriction_reversal(restriction_id,reversed_at,reason) select id,?,'CONFIRMED_SYSTEM_PAYMENT_FAILURE' from auction_restriction where user_id=? and ends_at>? on conflict do nothing",now,user,now);
        if (reversed > 0) notify(user,auction,"AUCTION_RESTRICTION_LIFTED","Auction restriction was lifted after a confirmed payment processing failure.",now);
    }
    void notify(UUID user, UUID auction, String type, String message, LocalDateTime now) {
        dsl.execute("insert into auction_notification(id,user_id,auction_id,type,message,created_at) values(?,?,?,?,?,?) on conflict(user_id,auction_id,type) do nothing",UUID.randomUUID(),user,auction,type,message,now);
    }
    static Instant instant(LocalDateTime value) { return value == null ? null : value.toInstant(ZoneOffset.UTC); }
}

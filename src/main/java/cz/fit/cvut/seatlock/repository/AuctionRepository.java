package cz.fit.cvut.seatlock.repository;

import cz.fit.cvut.seatlock.domain.Auction;
import cz.fit.cvut.seatlock.domain.Ticket;
import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.domain.enums.AuctionStatus;
import cz.fit.cvut.seatlock.generated.tables.records.AuctionRecord;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

import static cz.fit.cvut.seatlock.generated.Tables.AUCTION;

/** Persistence; lifecycle commands are coordinated by AuctionService. */
@Repository
@RequiredArgsConstructor
public class AuctionRepository {
    private final DSLContext dsl;

    public static org.jooq.Field<String> effectiveStatus(java.time.LocalDateTime snapshotTime) {
        org.jooq.Field<java.time.LocalDateTime> deadline = DSL.field("{0} + interval '1 hour'", java.time.LocalDateTime.class, AUCTION.ENDS_AT);
        org.jooq.Condition liveReservation = DSL.exists(DSL.selectOne().from(DSL.table("auction_reservation"))
                .where(DSL.field("auction_id",UUID.class).eq(AUCTION.ID))
                .and(DSL.field("expires_at",java.time.LocalDateTime.class).gt(snapshotTime)));
        org.jooq.Field<String> ended = DSL.when(AUCTION.CURRENT_LEADER_ID.isNull(),"EXPIRED")
                .when(deadline.le(snapshotTime),"PAYMENT_EXPIRED").otherwise("AWAITING_PAYMENT");
        return DSL.when(AUCTION.STATUS.eq("BUY_NOW_PENDING").and(liveReservation.not()),
                    DSL.when(AUCTION.ENDS_AT.gt(snapshotTime),"ACTIVE").otherwise(ended))
                .when(AUCTION.STATUS.eq("ACTIVE").and(AUCTION.ENDS_AT.le(snapshotTime)), ended)
                .when(AUCTION.STATUS.eq("AWAITING_PAYMENT").and(AUCTION.PAYMENT_DEADLINE.le(snapshotTime)),"PAYMENT_EXPIRED")
                .otherwise(AUCTION.STATUS);
    }


    public Optional<Auction> findById(UUID id) {
        return dsl.selectFrom(AUCTION).where(AUCTION.ID.eq(id)).fetchOptional(AuctionRepository::map);
    }

    public Optional<Auction> lock(UUID id) {
        return dsl.selectFrom(AUCTION).where(AUCTION.ID.eq(id)).forUpdate().fetchOptional(AuctionRepository::map);
    }

    public Optional<Auction> lockNextDue(java.time.LocalDateTime now) {
        var reservations = dsl.selectOne().from(org.jooq.impl.DSL.table("auction_reservation"))
                .where(org.jooq.impl.DSL.field("auction_id", UUID.class).eq(AUCTION.ID));
        return dsl.selectFrom(AUCTION).where(AUCTION.STATUS.eq("ACTIVE").and(AUCTION.ENDS_AT.le(now))
                .or(AUCTION.STATUS.eq("AWAITING_PAYMENT").and(AUCTION.PAYMENT_DEADLINE.le(now)))
                .or(AUCTION.STATUS.eq("BUY_NOW_PENDING").and(org.jooq.impl.DSL.notExists(reservations)
                        .or(org.jooq.impl.DSL.exists(reservations.and(org.jooq.impl.DSL.field("expires_at", java.time.LocalDateTime.class).le(now)))))))
                .orderBy(AUCTION.ENDS_AT.asc(), AUCTION.ID.asc()).limit(1).forUpdate().skipLocked()
                .fetchOptional(AuctionRepository::map);
    }

    public Optional<Auction> findUnfinishedByTicketId(UUID ticketId) {
        return dsl.selectFrom(AUCTION).where(AUCTION.TICKET_ID.eq(ticketId))
                .and(AUCTION.STATUS.in(AuctionStatus.ACTIVE.name(), AuctionStatus.AWAITING_PAYMENT.name(),
                        AuctionStatus.BUY_NOW_PENDING.name()))
                .fetchOptional(AuctionRepository::map);
    }

    public Auction save(Auction auction) {
        var record = dsl.newRecord(AUCTION);
        record.setId(auction.getId() == null ? UUID.randomUUID() : auction.getId());
        record.setTicketId(auction.getTicket().getId());
        record.setSellerId(auction.getSeller().getId());
        record.setOriginalPrice(auction.getOriginalPrice());
        record.setStartingPrice(auction.getStartingPrice());
        record.setCurrentPrice(auction.getCurrentPrice());
        record.setMaximumPrice(auction.getMaximumPrice());
        record.setMinimumIncrement(auction.getMinimumIncrement());
        record.setBuyNowPrice(auction.getBuyNowPrice());
        record.setCreatedAt(auction.getCreatedAt());
        record.setEndsAt(auction.getEndsAt());
        record.setCurrentLeaderId(auction.getCurrentLeader() == null ? null : auction.getCurrentLeader().getId());
        record.setWinnerId(auction.getWinner() == null ? null : auction.getWinner().getId());
        record.setStatus(auction.getStatus() == null ? null : auction.getStatus().name());
        record.setPaymentDeadline(auction.getPaymentDeadline());
        record.setCompletedAt(auction.getCompletedAt());
        if (auction.getId() == null) record.insert(); else record.update();
        return map(record);
    }

    private static Auction map(AuctionRecord record) {
        Auction auction = new Auction();
        auction.setId(record.getId());
        Ticket ticket = new Ticket();
        ticket.setId(record.getTicketId());
        auction.setTicket(ticket);
        auction.setSeller(user(record.getSellerId()));
        auction.setOriginalPrice(record.getOriginalPrice());
        auction.setStartingPrice(record.getStartingPrice());
        auction.setCurrentPrice(record.getCurrentPrice());
        auction.setMaximumPrice(record.getMaximumPrice());
        auction.setMinimumIncrement(record.getMinimumIncrement());
        auction.setBuyNowPrice(record.getBuyNowPrice());
        auction.setCreatedAt(record.getCreatedAt());
        auction.setEndsAt(record.getEndsAt());
        auction.setCurrentLeader(user(record.getCurrentLeaderId()));
        auction.setWinner(user(record.getWinnerId()));
        auction.setStatus(AuctionStatus.valueOf(record.getStatus()));
        auction.setPaymentDeadline(record.getPaymentDeadline());
        auction.setCompletedAt(record.getCompletedAt());
        return auction;
    }

    static User user(UUID id) {
        if (id == null) return null;
        User user = new User();
        user.setId(id);
        return user;
    }
}

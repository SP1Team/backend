package cz.fit.cvut.seatlock.repository;

import cz.fit.cvut.seatlock.domain.Auction;
import cz.fit.cvut.seatlock.domain.AutoBid;
import cz.fit.cvut.seatlock.domain.enums.AutoBidStatus;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.jooq.conf.Settings;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static cz.fit.cvut.seatlock.generated.Tables.APP_USER;
import static cz.fit.cvut.seatlock.generated.Tables.AUTO_BID;

@Repository
@RequiredArgsConstructor
public class AutoBidRepository {
    private final DSLContext dsl;

    public Optional<AutoBid> findByAuctionAndUserId(UUID auctionId, UUID userId) {
        return privateDsl().selectFrom(AUTO_BID).where(AUTO_BID.AUCTION_ID.eq(auctionId))
                .and(AUTO_BID.USER_ID.eq(userId)).fetchOptional(AutoBidRepository::map);
    }

    /** The auction and eligible bidder accounts have already been locked. */
    public List<AutoBid> strongestTwo(Auction auction, BigDecimal minimum) {
        return privateDsl().select(AUTO_BID.fields()).from(AUTO_BID)
                .join(APP_USER).on(APP_USER.ID.eq(AUTO_BID.USER_ID))
                .where(AUTO_BID.AUCTION_ID.eq(auction.getId())).and(AUTO_BID.STATUS.eq(AutoBidStatus.ACTIVE.name()))
                .and(AUTO_BID.USER_ID.ne(auction.getSeller().getId()))
                .and(APP_USER.ACCOUNT_STATUS.eq("ACTIVE"))
                .and(DSL.notExists(DSL.selectOne().from(DSL.table("auction_restriction"))
                        .where(DSL.field("user_id", UUID.class).eq(APP_USER.ID))
                        .and(DSL.field("ends_at", LocalDateTime.class).gt(DSL.field("timezone('UTC', clock_timestamp())", LocalDateTime.class)))
                        .and(DSL.notExists(DSL.selectOne().from(DSL.table("auction_restriction_reversal"))
                                .where(DSL.field("restriction_id", UUID.class).eq(DSL.field("auction_restriction.id", UUID.class)))))))
                .and(APP_USER.RESTRICTION_SYNCED_VERSION.ge(APP_USER.RESTRICTION_VERSION))
                .and(AUTO_BID.MAXIMUM_AMOUNT.between(minimum, auction.getMaximumPrice()))
                .orderBy(AUTO_BID.MAXIMUM_AMOUNT.desc(), AUTO_BID.UPDATED_AT.asc(), AUTO_BID.ID.asc())
                .limit(2).fetch(row -> map(row.into(AUTO_BID)));
    }

    /** Keep a strict order even if the PostgreSQL clock repeats or moves backwards. */
    public LocalDateTime nextUpdateTime(UUID auctionId, LocalDateTime now) {
        var last = privateDsl().select(DSL.max(AUTO_BID.UPDATED_AT)).from(AUTO_BID)
                .where(AUTO_BID.AUCTION_ID.eq(auctionId)).fetchSingle(0, LocalDateTime.class);
        return last == null || now.isAfter(last) ? now : last.plusNanos(1_000);
    }

    public void deactivateAll(UUID auctionId, LocalDateTime now) {
        privateWrite(() -> privateDsl().update(AUTO_BID).set(AUTO_BID.STATUS, AutoBidStatus.INACTIVE.name())
                .set(AUTO_BID.UPDATED_AT, DSL.greatest(AUTO_BID.UPDATED_AT, DSL.val(now)))
                .where(AUTO_BID.AUCTION_ID.eq(auctionId)).and(AUTO_BID.STATUS.eq(AutoBidStatus.ACTIVE.name())).execute());
    }

    public AutoBid save(AutoBid autoBid) {
        var record = privateDsl().newRecord(AUTO_BID);
        record.setId(autoBid.getId() == null ? UUID.randomUUID() : autoBid.getId());
        record.setAuctionId(autoBid.getAuction().getId());
        record.setUserId(autoBid.getUser().getId());
        record.setMaximumAmount(autoBid.getMaximumAmount());
        record.setStatus(autoBid.getStatus() == null ? null : autoBid.getStatus().name());
        record.setCreatedAt(autoBid.getCreatedAt());
        record.setUpdatedAt(autoBid.getUpdatedAt());
        privateWrite(() -> {
            if (autoBid.getId() == null) record.insert(); else record.update();
        });
        return map(record);
    }

    private static void privateWrite(Runnable write) {
        try {
            write.run();
        } catch (org.jooq.exception.DataAccessException | org.springframework.dao.DataAccessException failure) {
            // PostgreSQL constraint errors can include the entire row, including its limit.
            // Keep the failure transactional without passing that row to the REST error logger.
            throw new org.jooq.exception.DataAccessException("Automatic bidding write failed (" + failure.getClass().getSimpleName() + ")");
        }
    }

    private DSLContext privateDsl() {
        // The global configuration logs bind values and result sets at DEBUG, including secret ceilings.
        return DSL.using(dsl.configuration().derive(((Settings) dsl.settings().clone()).withExecuteLogging(false)));
    }

    private static AutoBid map(cz.fit.cvut.seatlock.generated.tables.records.AutoBidRecord record) {
        AutoBid autoBid = new AutoBid();
        autoBid.setId(record.getId());
        Auction auction = new Auction();
        auction.setId(record.getAuctionId());
        autoBid.setAuction(auction);
        autoBid.setUser(AuctionRepository.user(record.getUserId()));
        autoBid.setMaximumAmount(record.getMaximumAmount());
        autoBid.setStatus(AutoBidStatus.valueOf(record.getStatus()));
        autoBid.setCreatedAt(record.getCreatedAt());
        autoBid.setUpdatedAt(record.getUpdatedAt());
        return autoBid;
    }
}

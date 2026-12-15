package cz.fit.cvut.seatlock.repository;

import cz.fit.cvut.seatlock.domain.Auction;
import cz.fit.cvut.seatlock.domain.AuctionBid;
import cz.fit.cvut.seatlock.domain.enums.AuctionBidType;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

import static cz.fit.cvut.seatlock.generated.Tables.AUCTION_BID;

@Repository
@RequiredArgsConstructor
public class AuctionBidRepository {
    private final DSLContext dsl;

    /** Bids are append-only, including after the auction closes. */
    public AuctionBid insert(AuctionBid bid) {
        var record = dsl.newRecord(AUCTION_BID);
        record.setId(bid.getId() == null ? UUID.randomUUID() : bid.getId());
        record.setAuctionId(bid.getAuction().getId());
        record.setUserId(bid.getUser().getId());
        record.setAmount(bid.getAmount());
        record.setPlacedAt(bid.getPlacedAt());
        record.setType(bid.getType() == null ? null : bid.getType().name());
        record.insert();
        return map(record);
    }

    public List<AuctionBid> findByAuctionId(UUID auctionId) {
        // A manual bid and its automatic response share a single transaction timestamp.
        return dsl.selectFrom(AUCTION_BID).where(AUCTION_BID.AUCTION_ID.eq(auctionId))
                .orderBy(AUCTION_BID.PLACED_AT.asc(), AUCTION_BID.AMOUNT.asc(), AUCTION_BID.ID.asc())
                .fetch(AuctionBidRepository::map);
    }

    private static AuctionBid map(cz.fit.cvut.seatlock.generated.tables.records.AuctionBidRecord record) {
        AuctionBid bid = new AuctionBid();
        bid.setId(record.getId());
        Auction auction = new Auction();
        auction.setId(record.getAuctionId());
        bid.setAuction(auction);
        bid.setUser(AuctionRepository.user(record.getUserId()));
        bid.setAmount(record.getAmount());
        bid.setPlacedAt(record.getPlacedAt());
        bid.setType(AuctionBidType.valueOf(record.getType()));
        return bid;
    }
}

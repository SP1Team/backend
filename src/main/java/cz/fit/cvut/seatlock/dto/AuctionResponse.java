package cz.fit.cvut.seatlock.dto;

import cz.fit.cvut.seatlock.domain.enums.AuctionStatus;
import tools.jackson.databind.annotation.JsonSerialize;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** No participant identity, payment secrets or automatic bidding configuration. */
public record AuctionResponse(UUID id, UUID ticketId, UUID activityId, String activityName,
        Instant eventStartsAt, @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal originalPrice,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal startingPrice,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal currentPrice,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal minimumIncrement,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal maximumPrice,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal buyNowPrice,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal buyNowSellerPayout,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal buyNowPlatformCommission,
        Instant createdAt, Instant endsAt, Instant completedAt,
        Instant paymentDeadline, AuctionStatus status, boolean hasBids,
        boolean seller, boolean leading, boolean winner, Instant serverTime,
        String hallName, String city, int rowNumber, int seatNumber,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal nextBidAmount,
        boolean canBid, boolean canCancel,
        Instant buyNowDeadline, UUID buyNowReservationId, boolean buyNowReservedByMe, boolean canBuyNow, boolean canPay, boolean canCancelBuyNow,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal paymentAmount,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal sellerAmount,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal platformCommission,
        UUID buyerOrderId, Instant paidAt, Instant auctionRestrictionUntil,
        long bidCount, boolean participating, String activityDescription, String category, String leaderLabel) {}

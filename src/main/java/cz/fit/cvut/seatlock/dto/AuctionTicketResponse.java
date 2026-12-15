package cz.fit.cvut.seatlock.dto;

import tools.jackson.databind.annotation.JsonSerialize;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Owner-only view. Eligibility and indicative prices are rechecked transactionally at creation. */
public record AuctionTicketResponse(UUID ticketId, UUID orderId, UUID activityId, String activityName,
        Instant eventStartsAt, String hallName, String city, int rowNumber, int seatNumber,
        String ticketType, String ticketStatus, String orderStatus,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal originalPrice,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal startingPrice,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal minimumIncrement,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal maximumPrice,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal buyNowPrice,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal buyNowSellerPayout,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal buyNowPlatformCommission,
        boolean eligible, String ineligibilityReason, long maxDurationSeconds,
        UUID auctionId, Instant serverTime) {}

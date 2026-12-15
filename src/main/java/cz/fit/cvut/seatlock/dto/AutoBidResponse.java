package cz.fit.cvut.seatlock.dto;

import tools.jackson.databind.annotation.JsonSerialize;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Owner-only setting. Never embed in the public auction or history projections. */
public record AutoBidResponse(UUID auctionId, boolean active,
        @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal maximumAmount, Instant updatedAt) {
    @Override public String toString() { return "AutoBidResponse[redacted]"; }
}

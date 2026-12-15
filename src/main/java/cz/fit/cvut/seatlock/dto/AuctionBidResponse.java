package cz.fit.cvut.seatlock.dto;

import cz.fit.cvut.seatlock.domain.enums.AuctionBidType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.annotation.JsonSerialize;

public record AuctionBidResponse(UUID id, UUID auctionId, @JsonSerialize(using = AuctionDecimalSerializer.class) BigDecimal amount,
        Instant placedAt, boolean own, AuctionBidType type, String bidderLabel) {
    public AuctionBidResponse(UUID id, UUID auctionId, BigDecimal amount, Instant placedAt, boolean own, AuctionBidType type) {
        this(id, auctionId, amount, placedAt, own, type, null);
    }
}

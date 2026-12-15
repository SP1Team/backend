package cz.fit.cvut.seatlock.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

public record PlaceAuctionBidRequest(@NotNull @Positive BigDecimal amount) {}

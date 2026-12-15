package cz.fit.cvut.seatlock.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

public record SetAutoBidRequest(@NotNull @Positive BigDecimal maximumAmount) {
    @Override public String toString() { return "SetAutoBidRequest[redacted]"; }
}

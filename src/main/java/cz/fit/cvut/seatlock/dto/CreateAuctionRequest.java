package cz.fit.cvut.seatlock.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

public record CreateAuctionRequest(@NotNull UUID ticketId,
        @NotNull @Positive Long durationSeconds) {}

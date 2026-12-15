package cz.fit.cvut.seatlock.dto;

import jakarta.validation.constraints.*;

public record UnbanUserRequest(@NotNull @PositiveOrZero Long expectedVersion) {}

package cz.fit.cvut.seatlock.dto;

import jakarta.validation.constraints.*;

public record BanUserRequest(@NotBlank @Size(max = 1000) String reason,
                             @NotNull @PositiveOrZero Long expectedVersion) {}

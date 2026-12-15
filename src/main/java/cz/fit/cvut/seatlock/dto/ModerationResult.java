package cz.fit.cvut.seatlock.dto;

import java.util.UUID;

public record ModerationResult(UUID id, String status, long restrictionVersion, boolean synchronizationPending) {}

package cz.fit.cvut.seatlock.dto;

import java.time.LocalDateTime;
import java.util.UUID;

public record ModerationAudit(UUID id, String action, String reason, UUID actorId, LocalDateTime createdAt) {}

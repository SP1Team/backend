package cz.fit.cvut.seatlock.dto;

import java.time.Instant;
import java.util.UUID;

public record NotificationResponse(UUID id, String type, String title, String message, Instant createdAt,
        boolean read, Instant readAt, String entityType, UUID entityId, String link) {}

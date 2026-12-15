package cz.fit.cvut.seatlock.dto;
import java.time.Instant;
import java.util.UUID;
public record AuctionNotification(UUID id, UUID auctionId, String type, String message, Instant createdAt, Instant readAt) {}

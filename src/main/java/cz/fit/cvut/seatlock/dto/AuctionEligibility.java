package cz.fit.cvut.seatlock.dto;
import java.time.Instant;
public record AuctionEligibility(int unpaidWins, int threshold, int banDays, Instant restrictedUntil, Instant serverTime) {}

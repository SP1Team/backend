package cz.fit.cvut.seatlock.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Inclusive date range in the event's Europe/Prague calendar; current-price bounds. */
public record AuctionFilters(String city, String category, LocalDate eventDateFrom, LocalDate eventDateTo,
        BigDecimal minPrice, BigDecimal maxPrice) {
    public static final AuctionFilters NONE = new AuctionFilters(null, null, null, null, null, null);
}

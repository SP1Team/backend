package cz.fit.cvut.seatlock.dto;

import cz.fit.cvut.seatlock.domain.enums.TicketType;

public record PriceZoneInfo(
    TicketType type,
    Double price,
    String priceExact
) {
    public PriceZoneInfo(TicketType type, Double price) {
        this(type, price, price == null || !Double.isFinite(price) ? null : java.math.BigDecimal.valueOf(price).toPlainString());
    }
}

package cz.fit.cvut.seatlock.dto;

import cz.fit.cvut.seatlock.domain.enums.TicketType;
import java.util.UUID;

public record SeatMapTicket(
        UUID id,
        int seat,
        int row,
        TicketType type,
        Double price,
        String priceExact
) {
    public SeatMapTicket(UUID id, int seat, int row, TicketType type, Double price) {
        this(id, seat, row, type, price, price == null || !Double.isFinite(price) ? null : java.math.BigDecimal.valueOf(price).toPlainString());
    }
}

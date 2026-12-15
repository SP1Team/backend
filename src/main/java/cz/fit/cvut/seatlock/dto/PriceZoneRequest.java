package cz.fit.cvut.seatlock.dto;

import cz.fit.cvut.seatlock.domain.enums.TicketType;
import jakarta.validation.constraints.NotNull;
import cz.fit.cvut.seatlock.exception.EventPricingException;

import java.util.List;
import java.util.UUID;
import java.math.BigDecimal;

public record PriceZoneRequest(
        @NotNull(message = "Ticket type must not be null")
        TicketType ticketType,

        Double price,

        List<@NotNull(message = "Seat ID must not be null") UUID> seatIds,
        String priceExact
) {
    private static final int MAX_INTEGER_DIGITS = 131072;
    private static final int MAX_SCALE = 16383;

    public PriceZoneRequest(TicketType ticketType, Double price, List<UUID> seatIds) {
        this(ticketType, price, seatIds, null);
    }

    /** The new string path never passes through a binary floating-point representation. */
    public BigDecimal amount() {
        BigDecimal exact = null;
        if (priceExact != null) {
            if (!priceExact.matches("[0-9]+(?:\\.[0-9]+)?")) throw invalid();
            exact = new BigDecimal(priceExact);
        }
        if (price != null && (!Double.isFinite(price) || price <= 0)) throw invalid();
        if (exact == null && price != null) exact = BigDecimal.valueOf(price);
        if (exact == null || exact.signum() <= 0 || exact.scale() > MAX_SCALE || exact.precision() - exact.scale() > MAX_INTEGER_DIGITS)
            throw invalid();
        if (priceExact != null && price != null && exact.compareTo(BigDecimal.valueOf(price)) != 0)
            throw new EventPricingException("PRICE_FIELDS_CONFLICT", "price and priceExact must specify the same amount");
        return exact;
    }

    private static EventPricingException invalid() {
        return new EventPricingException("INVALID_PRICE", "Price must be a positive finite decimal within NUMERIC precision and scale limits");
    }
}

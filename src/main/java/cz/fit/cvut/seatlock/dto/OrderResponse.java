package cz.fit.cvut.seatlock.dto;

import cz.fit.cvut.seatlock.domain.enums.OrderHistorySection;

import java.util.List;
import java.util.UUID;

public record OrderResponse(
        UUID id,
        Double totalPrice,
        String status,
        String createdAt,
        List<OrderTicketResponse> tickets,
        OrderActivityResponse activity,
        String totalPriceExact,
        OrderHistorySection historySection,
        Integer totalTicketCount,
        Integer ownedTicketCount,
        Integer transferredTicketCount
) {
    public OrderResponse(UUID id, Double totalPrice, String status, String createdAt,
            List<OrderTicketResponse> tickets, OrderActivityResponse activity, String totalPriceExact) {
        this(id, totalPrice, status, createdAt, tickets, activity, totalPriceExact,
                null, null, null, null);
    }

    public OrderResponse(UUID id, Double totalPrice, String status, String createdAt,
            List<OrderTicketResponse> tickets, OrderActivityResponse activity) {
        this(id, totalPrice, status, createdAt, tickets, activity,
                totalPrice == null || !Double.isFinite(totalPrice) ? null : java.math.BigDecimal.valueOf(totalPrice).toPlainString());
    }
}

package cz.fit.cvut.seatlock.dto;

import cz.fit.cvut.seatlock.domain.Hall;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public record AssistantOrderCard(
        String type,
        UUID orderId,
        String name,
        String date,
        String startTime,
        String endTime,
        String hallName,
        String city,
        List<AssistantOrderSeat> seats,
        Double totalPrice,
        String orderStatus,
        String url
) implements AssistantCardReference {

    public AssistantOrderCard {
        seats = List.copyOf(seats);
    }

    public static AssistantOrderCard from(OrderResponse order) {
        OrderActivityResponse activity = order.activity();
        Hall hall = activity.hall();
        List<AssistantOrderSeat> seats = order.tickets().stream()
                .map(ticket -> new AssistantOrderSeat(ticket.rowNumber(), ticket.seatNumber()))
                .sorted(Comparator.comparingInt(AssistantOrderSeat::rowNumber)
                        .thenComparingInt(AssistantOrderSeat::seatNumber))
                .toList();
        return new AssistantOrderCard("order", order.id(), activity.name(), activity.date(),
                formatTime(activity.startTime()), formatTime(activity.endTime()),
                hall == null ? null : hall.getName(), hall == null ? null : hall.getCity(),
                seats, order.totalPrice(), order.status(), "/my-orders/" + order.id());
    }

    @Override
    public UUID referenceId() {
        return orderId;
    }

    private static String formatTime(String time) {
        return time == null ? null : LocalTime.parse(time).format(DateTimeFormatter.ofPattern("HH:mm"));
    }
}

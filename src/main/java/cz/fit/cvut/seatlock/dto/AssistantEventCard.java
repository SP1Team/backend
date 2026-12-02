package cz.fit.cvut.seatlock.dto;

import cz.fit.cvut.seatlock.domain.Activity;
import cz.fit.cvut.seatlock.domain.Hall;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.List;

public record AssistantEventCard(
        String type,
        UUID eventId,
        String name,
        String date,
        String startTime,
        String endTime,
        String hallName,
        String city,
        String description,
        String url,
        List<AssistantAction> actions
) implements AssistantCardReference {
    public AssistantEventCard {
        actions = List.copyOf(actions);
    }

    public AssistantEventCard(String type, UUID eventId, String name, String date, String startTime, String endTime,
                              String hallName, String city, String description, String url) {
        this(type, eventId, name, date, startTime, endTime, hallName, city, description, url, List.of());
    }

    public AssistantEventCard withActions(List<AssistantAction> actions) {
        return new AssistantEventCard(type, eventId, name, date, startTime, endTime, hallName, city, description, url, actions);
    }
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    public static AssistantEventCard from(Activity activity, Hall hall, boolean includeDescription) {
        return new AssistantEventCard("event", activity.getId(), activity.getName(), activity.getDate().toString(),
                formatTime(activity.getStartTime()), formatTime(activity.getEndTime()),
                hall == null ? null : hall.getName(), hall == null ? null : hall.getCity(),
                includeDescription ? activity.getDescription() : null, eventUrl(activity.getId()));
    }

    public static String eventUrl(UUID eventId) {
        return "/event/" + eventId + "/seatmap";
    }

    @Override
    public UUID referenceId() {
        return eventId;
    }

    private static String formatTime(LocalTime time) {
        return time == null ? null : time.format(TIME_FORMAT);
    }
}

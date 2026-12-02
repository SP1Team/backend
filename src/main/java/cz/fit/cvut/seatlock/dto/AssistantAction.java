package cz.fit.cvut.seatlock.dto;

public record AssistantAction(String id, Type type, Kind kind, String label, String question) {
    public enum Kind { SEND_MESSAGE, FILL_INPUT }
    public enum Type { MORE_EVENTS, MORE_FAVORITES, MORE_ORDERS, CHANGE_CITY, CHANGE_DATES, EVENT_DETAILS, HOW_TO_BUY }
}

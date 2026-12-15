package cz.fit.cvut.seatlock.dto;

import java.util.List;

public record NotificationPage(List<NotificationResponse> content, long totalElements, long totalPages,
        int number, int size, long unreadCount, String revision) {}

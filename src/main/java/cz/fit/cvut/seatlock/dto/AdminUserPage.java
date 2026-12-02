package cz.fit.cvut.seatlock.dto;

import java.util.List;

public record AdminUserPage(
        List<AdminUserResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
}

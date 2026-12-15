package cz.fit.cvut.seatlock.dto;

import java.util.UUID;

public record UserResponse(
        UUID id,
        String name,
        String surname,
        String email,
        String role,
        String phone,
        String status
) {
    public UserResponse(UUID id, String name, String surname, String email, String role, String phone) {
        this(id, name, surname, email, role, phone, "ACTIVE");
    }
}

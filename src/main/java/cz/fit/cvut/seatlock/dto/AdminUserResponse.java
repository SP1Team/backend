package cz.fit.cvut.seatlock.dto;

import java.util.UUID;

/** Deliberately excludes credentials and private contact details. */
public record AdminUserResponse(UUID id, String email, String name, String surname, String role, String status, long restrictionVersion) {
    public AdminUserResponse(UUID id, String email, String name, String surname, String role) {
        this(id, email, name, surname, role, "ACTIVE", 0);
    }
}

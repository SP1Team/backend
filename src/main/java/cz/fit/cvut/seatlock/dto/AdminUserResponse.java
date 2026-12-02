package cz.fit.cvut.seatlock.dto;

import java.util.UUID;

/** Deliberately excludes credentials and private contact details. */
public record AdminUserResponse(UUID id, String email, String name, String surname, String role) {
}

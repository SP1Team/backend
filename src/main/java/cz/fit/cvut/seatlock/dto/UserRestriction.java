package cz.fit.cvut.seatlock.dto;

import java.util.UUID;

public record UserRestriction(UUID id, String status, long restrictionVersion, long lastBanVersion,
                              long synchronizedVersion) {
    public boolean banned() { return "BANNED".equals(status); }
    public ModerationResult result() {
        return new ModerationResult(id, status, restrictionVersion, synchronizedVersion < restrictionVersion);
    }
}

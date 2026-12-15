package cz.fit.cvut.seatlock.dto;

import java.util.List;
import java.util.UUID;

public record UserModerationResponse(UUID id, String status, long restrictionVersion,
                                     boolean synchronizationPending, List<ModerationAudit> history) {}

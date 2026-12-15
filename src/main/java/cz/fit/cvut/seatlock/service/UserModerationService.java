package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.AdminUserException;
import cz.fit.cvut.seatlock.repository.UserModerationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Transactional(readOnly = true)
public class UserModerationService {
    private final UserModerationRepository repository;

    @Transactional
    public void change(UUID actor, UUID target, boolean banned, String reason, long expectedVersion) {
        if (actor == null || actor.equals(target)) throw conflict("SELF_BAN_FORBIDDEN", "You cannot restrict your own account");
        var user = repository.lock(target).orElseThrow(() -> new AdminUserException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found"));
        if (user.getRole() == Role.ROLE_ADMIN) throw conflict("ADMIN_BAN_FORBIDDEN", "Administrator accounts cannot be restricted");
        if (banned && (reason == null || reason.isBlank() || reason.trim().length() > 1000))
            throw new AdminUserException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "A ban reason of 1 to 1000 characters is required");
        boolean current = user.getAccountStatus() == cz.fit.cvut.seatlock.domain.enums.AccountStatus.BANNED;
        if (current == banned) return; // Repeated commands do not duplicate audit or clear new holds.
        if (expectedVersion != user.getRestrictionVersion()) throw conflict("USER_STATUS_CONFLICT", "Account status changed; refresh and try again");
        long version = Math.addExact(user.getRestrictionVersion(), 1);
        repository.change(target, banned, version, banned ? version : user.getLastBanVersion());
        repository.audit(target, actor, banned, banned ? reason.trim() : null);
    }
    public UserModerationResponse detail(UUID id) {
        var r = repository.find(id).orElseThrow(() -> new AdminUserException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found"));
        return new UserModerationResponse(id, r.status(), r.restrictionVersion(), r.result().synchronizationPending(), repository.history(id));
    }
    private AdminUserException conflict(String code, String message) { return new AdminUserException(HttpStatus.CONFLICT, code, message); }
}

package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.dto.AdminUserPage;
import cz.fit.cvut.seatlock.dto.RegisterRequest;
import cz.fit.cvut.seatlock.exception.AdminUserException;
import cz.fit.cvut.seatlock.repository.AdminUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
@PreAuthorize("hasRole('ADMIN')")
public class AdminUserService {
    private final AdminUserRepository repository;
    private final AuthService authService;

    public AdminUserPage list(int page, int size, String query) { return list(page, size, query, "ALL"); }

    public AdminUserPage list(int page, int size, String query, String status) {
        if (!java.util.Set.of("ALL", "ACTIVE", "BANNED").contains(status))
            throw new AdminUserException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid account status filter");
        String normalizedQuery = query == null ? "" : query.trim();
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE
                || normalizedQuery.length() > 255) {
            throw new AdminUserException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "Page must be non-negative, size must be 1 to 100 and search must not exceed 255 characters");
        }
        long total = repository.count(normalizedQuery, status);
        return new AdminUserPage(repository.findPage(page, size, normalizedQuery, status), page, size,
                total, (int) ((total + size - 1) / size));
    }

    @Transactional
    public void register(RegisterRequest input) {
        // Reuse the public registration rules, hashing and fixed ROLE_CUSTOMER assignment.
        authService.register(input);
    }

    @Transactional
    public void delete(UUID currentUserId, UUID targetUserId) {
        if (currentUserId == null) {
            throw new AccessDeniedException("Administrator identity is required");
        }
        if (currentUserId.equals(targetUserId)) {
            throw conflict("SELF_DELETE_FORBIDDEN", "You cannot delete your own account");
        }
        try {
            var target = repository.findByIdForUpdate(targetUserId)
                    .orElseThrow(() -> new AdminUserException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found"));
            // Protect all administrators, including the last one and concurrent administrators.
            if (Role.ROLE_ADMIN.name().equals(target.role())) {
                throw conflict("ADMIN_DELETE_FORBIDDEN", "Administrator accounts cannot be deleted");
            }
            if (repository.hasOrders(targetUserId)) {
                throw conflict("USER_HAS_ORDERS", "Users with orders cannot be deleted; booking history is preserved");
            }
            repository.deleteFavorites(targetUserId);
            if (!repository.delete(targetUserId)) {
                throw conflict("USER_DELETE_CONFLICT", "User could not be deleted; refresh and try again");
            }
        } catch (DataIntegrityViolationException | org.jooq.exception.IntegrityConstraintViolationException ex) {
            // The runtime exception rolls back favorites too. Never cascade unknown related data.
            throw conflict("USER_DELETE_CONFLICT", "User has related data and cannot be deleted");
        }
    }

    private AdminUserException conflict(String code, String message) {
        return new AdminUserException(HttpStatus.CONFLICT, code, message);
    }
}

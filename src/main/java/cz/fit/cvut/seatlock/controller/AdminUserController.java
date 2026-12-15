package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.service.UserModerationService;
import cz.fit.cvut.seatlock.service.RestrictionSyncService;
import cz.fit.cvut.seatlock.dto.RegisterRequest;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import cz.fit.cvut.seatlock.service.AdminUserService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/users")
@RequiredArgsConstructor
public class AdminUserController {
    private final AdminUserService service;
    private final UserModerationService moderation;
    private final RestrictionSyncService synchronization;

    @GetMapping
    public AdminUserPage list(@RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "20") int size,
                              @RequestParam(defaultValue = "") String q,
                              @RequestParam(defaultValue = "ALL") String status) {
        return service.list(page, size, q, status);
    }

    @PostMapping
    public ResponseEntity<Void> register(@Valid @RequestBody RegisterRequest input) {
        service.register(input);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping("/{id}/ban")
    public ResponseEntity<ModerationResult> ban(@AuthenticationPrincipal SeatlockUserDetails details,
                                               @PathVariable UUID id, @Valid @RequestBody BanUserRequest input) {
        moderation.change(details == null ? null : details.getId(), id, true, input.reason(), input.expectedVersion());
        return synchronizationResult(id);
    }

    @PostMapping("/{id}/unban")
    public ResponseEntity<ModerationResult> unban(@AuthenticationPrincipal SeatlockUserDetails details,
                                                 @PathVariable UUID id, @Valid @RequestBody UnbanUserRequest input) {
        moderation.change(details == null ? null : details.getId(), id, false, null, input.expectedVersion());
        return synchronizationResult(id);
    }

    @GetMapping("/{id}/moderation")
    public UserModerationResponse moderation(@PathVariable UUID id) { return moderation.detail(id); }

    private ResponseEntity<ModerationResult> synchronizationResult(UUID id) {
        ModerationResult result = synchronization.deliver(id);
        return ResponseEntity.status(result.synchronizationPending() ? 202 : 200).body(result);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal SeatlockUserDetails details, @PathVariable UUID id) {
        service.delete(details == null ? null : details.getId(), id);
        return ResponseEntity.noContent().build();
    }
}

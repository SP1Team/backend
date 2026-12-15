package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.ModerationResult;
import cz.fit.cvut.seatlock.exception.AdminUserException;
import cz.fit.cvut.seatlock.repository.UserModerationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class RestrictionSyncService {
    private final UserModerationRepository repository;
    private final SocketRestrictionClient client;

    public ModerationResult deliver(UUID id) {
        var state = repository.find(id).orElseThrow(() -> new AdminUserException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found"));
        if (state.synchronizedVersion() < state.restrictionVersion()) {
            try {
                client.deliver(state);
                repository.acknowledge(id, state.restrictionVersion());
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                log.warn("Restriction synchronization pending for user {} at version {}", id, state.restrictionVersion());
            }
        }
        return repository.find(id).orElseThrow().result();
    }
    @Scheduled(fixedDelayString = "${seatlock.restrictions.retry-ms:2000}")
    public void retryPending() {
        for (UUID id : repository.pending()) {
            try { deliver(id); } catch (RuntimeException ex) { log.warn("Restriction synchronization will be retried for user {}", id); }
        }
    }
}

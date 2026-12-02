package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.dto.AdminUserPage;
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

    @GetMapping
    public AdminUserPage list(@RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "20") int size,
                              @RequestParam(defaultValue = "") String q) {
        return service.list(page, size, q);
    }

    @PostMapping
    public ResponseEntity<Void> register(@Valid @RequestBody RegisterRequest input) {
        service.register(input);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal SeatlockUserDetails details, @PathVariable UUID id) {
        service.delete(details == null ? null : details.getId(), id);
        return ResponseEntity.noContent().build();
    }
}

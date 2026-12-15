package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import cz.fit.cvut.seatlock.service.*;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.UUID;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {
    private final NotificationService service;
    private final NotificationStream stream;
    @ModelAttribute
    void privateResponse(HttpServletResponse response) { response.setHeader("Cache-Control","private, no-store"); }
    @GetMapping
    public NotificationPage history(@AuthenticationPrincipal SeatlockUserDetails user,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return service.history(user.getId(),page,size);
    }
    @GetMapping("/unread-count")
    public NotificationState state(@AuthenticationPrincipal SeatlockUserDetails user) { return service.state(user.getId()); }
    @PatchMapping("/{id}/read")
    public NotificationState read(@AuthenticationPrincipal SeatlockUserDetails user,@PathVariable UUID id) { return service.read(user.getId(),id); }
    @PatchMapping("/read-all")
    public NotificationState readAll(@AuthenticationPrincipal SeatlockUserDetails user) { return service.readAll(user.getId()); }
    @GetMapping(value="/stream",produces="text/event-stream")
    public SseEmitter stream(@AuthenticationPrincipal SeatlockUserDetails user,HttpServletResponse response) {
        response.setHeader("X-Accel-Buffering","no"); return stream.open(user.getId());
    }
}

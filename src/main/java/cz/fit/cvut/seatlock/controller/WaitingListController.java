package cz.fit.cvut.seatlock.controller;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import cz.fit.cvut.seatlock.service.WaitingListService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;
@RestController
public class WaitingListController {
 private final WaitingListService service;
 public WaitingListController(WaitingListService service){this.service=service;}
 @ModelAttribute void privateResponse(HttpServletResponse response){response.setHeader("Cache-Control","private, no-store");}
 @GetMapping("/api/activities/{id}/waiting-list") public WaitingListState state(@AuthenticationPrincipal SeatlockUserDetails user,@PathVariable UUID id){return service.state(user==null?null:user.getId(),id);}
 @PostMapping("/api/activities/{id}/waiting-list") public WaitingListState join(@AuthenticationPrincipal SeatlockUserDetails user,@PathVariable UUID id){return service.join(user.getId(),id);}
 @DeleteMapping("/api/activities/{id}/waiting-list") public WaitingListState leave(@AuthenticationPrincipal SeatlockUserDetails user,@PathVariable UUID id){return service.leave(user.getId(),id);}
 @GetMapping("/api/waiting-list") public WaitingListPage mine(@AuthenticationPrincipal SeatlockUserDetails user,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="20")int size){return service.mine(user.getId(),page,size);}
}

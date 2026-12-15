package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.domain.enums.AuctionStatus;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import cz.fit.cvut.seatlock.service.AuctionService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/auctions")
@RequiredArgsConstructor
public class AuctionController {
    private final AuctionService service;
    private final cz.fit.cvut.seatlock.service.AuctionPaymentCommands payments;

    @ModelAttribute
    void preventSharedCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
    }

    @PostMapping("/{id}/buy-now")
    public AuctionResponse reserve(@AuthenticationPrincipal SeatlockUserDetails user,@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key) { return service.reserveBuyNow(user.getId(),key,id); }
    @PostMapping("/{id}/buy-now/cancel")
    public AuctionResponse release(@AuthenticationPrincipal SeatlockUserDetails user,@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,@RequestBody AuctionPaymentRequest input) { return service.cancelBuyNow(user.getId(),key,id,input); }
    @PostMapping("/{id}/pay")
    public AuctionResponse pay(@AuthenticationPrincipal SeatlockUserDetails user,@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,@RequestBody(required=false) AuctionPaymentRequest input) { return payments.pay(user.getId(),key,id,input); }
    @GetMapping("/eligibility")
    public AuctionEligibility eligibility(@AuthenticationPrincipal SeatlockUserDetails user) { return service.eligibility(user.getId()); }
    @GetMapping("/notifications")
    public AuctionPage<AuctionNotification> notifications(@AuthenticationPrincipal SeatlockUserDetails user,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) { return service.notifications(user.getId(),page,size); }
    @PostMapping("/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(@AuthenticationPrincipal SeatlockUserDetails user,@PathVariable UUID id) { service.readNotification(user.getId(),id); }

    @GetMapping("/my-tickets")
    public AuctionPage<AuctionTicketResponse> tickets(@AuthenticationPrincipal SeatlockUserDetails user,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) UUID ticketId) {
        return service.myTickets(user.getId(), page, size, ticketId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AuctionResponse create(@AuthenticationPrincipal SeatlockUserDetails user,
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody CreateAuctionRequest input) {
        return service.create(user.getId(), key, input);
    }
    @GetMapping("/{id}")
    public AuctionResponse get(@AuthenticationPrincipal SeatlockUserDetails user, @PathVariable UUID id) {
        return service.get(id, user == null ? null : user.getId());
    }
    @GetMapping("/filters")
    public AuctionFilterOptions filters() { return service.filterOptions(); }

    @GetMapping({"", "/mine", "/participating", "/won", "/awaiting-payment", "/sales-history", "/history"})
    public AuctionPage<AuctionResponse> list(@AuthenticationPrincipal SeatlockUserDetails user,
            jakarta.servlet.http.HttpServletRequest request, @RequestParam(required = false) AuctionStatus status,
            @RequestParam(required = false) UUID activityId, @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "endsAt") String sort, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String city, @RequestParam(required = false) String category,
            @RequestParam(required = false) java.time.LocalDate eventDateFrom,
            @RequestParam(required = false) java.time.LocalDate eventDateTo,
            @RequestParam(required = false) java.math.BigDecimal minPrice,
            @RequestParam(required = false) java.math.BigDecimal maxPrice) {
        String path = request.getRequestURI();
        String scope = path.substring(path.lastIndexOf('/') + 1);
        if (scope.equals("auctions")) scope = "all";
        return service.list(user == null ? null : user.getId(), scope, status, activityId, q, sort, page, size,
                new AuctionFilters(city, category, eventDateFrom, eventDateTo, minPrice, maxPrice));
    }
    @PostMapping("/{id}/cancel")
    public AuctionResponse cancel(@AuthenticationPrincipal SeatlockUserDetails user, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key) { return service.cancel(user.getId(), key, id); }
    @PostMapping("/{id}/bids")
    @ResponseStatus(HttpStatus.CREATED)
    public AuctionBidResponse bid(@AuthenticationPrincipal SeatlockUserDetails user, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody PlaceAuctionBidRequest input) {
        return service.bid(user.getId(), key, id, input);
    }
    @GetMapping("/{id}/bids")
    public AuctionPage<AuctionBidResponse> history(@AuthenticationPrincipal SeatlockUserDetails user,
            @PathVariable UUID id, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.history(id, user == null ? null : user.getId(), page, size);
    }

    @GetMapping("/{id}/auto-bid")
    public AutoBidResponse autoBid(@AuthenticationPrincipal SeatlockUserDetails user, @PathVariable UUID id) {
        return service.myAutoBid(user.getId(), id);
    }

    @PutMapping("/{id}/auto-bid")
    public AutoBidResponse setAutoBid(@AuthenticationPrincipal SeatlockUserDetails user, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody SetAutoBidRequest input) {
        return service.setAutoBid(user.getId(), key, id, input);
    }

    @DeleteMapping("/{id}/auto-bid")
    public AutoBidResponse disableAutoBid(@AuthenticationPrincipal SeatlockUserDetails user, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key) {
        return service.disableAutoBid(user.getId(), key, id);
    }
}

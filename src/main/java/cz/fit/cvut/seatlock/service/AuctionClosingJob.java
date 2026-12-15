package cz.fit.cvut.seatlock.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class AuctionClosingJob {
    private final AuctionService service;

    @Scheduled(fixedDelayString = "${seatlock.auctions.close-delay-ms:1000}")
    public void closeDue() {
        try {
            for (int i = 0; i < 200 && service.finishNextDue(); i++) { /* one transaction per auction */ }
        } catch (RuntimeException exception) {
            // No private bid configuration or database bind values in logs. Retry on the next poll.
            log.warn("Auction completion will retry ({})", exception.getClass().getSimpleName());
        }
    }
}

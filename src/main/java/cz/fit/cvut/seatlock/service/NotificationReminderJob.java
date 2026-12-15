package cz.fit.cvut.seatlock.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class NotificationReminderJob {
    private final NotificationReminders reminders;
    private final AuctionService auctions;
    @Scheduled(fixedDelayString="${seatlock.notifications.reminder-delay-ms:1000}")
    public void run() {
        try {
            for(var id:reminders.auctionCandidates()) auctions.remind(id);
            for(var id:reminders.ticketCandidates()) reminders.remindTicket(id);
        } catch(RuntimeException failure) {
            log.warn("Notification reminders will retry ({})",failure.getClass().getSimpleName());
        }
    }
}

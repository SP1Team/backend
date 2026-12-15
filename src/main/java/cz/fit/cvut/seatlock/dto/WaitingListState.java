package cz.fit.cvut.seatlock.dto;
import java.time.*;
import java.util.UUID;
public record WaitingListState(UUID activityId,String activityName,LocalDate date,LocalTime startTime,LocalTime endTime,
 String status,boolean subscribed,boolean eligible,long availableSeatCount,long saleSeatCount,String reason,String purchaseLink,Instant joinedAt) {}

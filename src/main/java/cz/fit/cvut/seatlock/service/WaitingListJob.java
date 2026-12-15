package cz.fit.cvut.seatlock.service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.slf4j.*;
@Component
public class WaitingListJob {
 private static final Logger log=LoggerFactory.getLogger(WaitingListJob.class);
 private final WaitingListChanges changes;private final SocketAvailabilityClient sockets;
 public WaitingListJob(WaitingListChanges changes,SocketAvailabilityClient sockets){this.changes=changes;this.sockets=sockets;}
 @Scheduled(fixedDelayString="${seatlock.waiting-list.poll-ms:1000}")
 public void run(){
  for(var event:changes.expired())changes.expire(event);
  try{for(var event:sockets.events()){changes.release(event);sockets.acknowledge(event.id());}}
  catch(Exception e){log.debug("Waiting-list availability delivery deferred");}
 }
}

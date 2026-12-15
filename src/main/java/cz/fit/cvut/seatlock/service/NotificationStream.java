package cz.fit.cvut.seatlock.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** SSE is a committed-state invalidation channel; the persistent inbox is the delivery ledger. */
@Component
public class NotificationStream {
    private final NotificationService service;
    private final ConcurrentHashMap<UUID,Connection> connections=new ConcurrentHashMap<>();
    public NotificationStream(NotificationService service) { this.service=service; }
    private static class Connection {
        final UUID user;
        final SseEmitter emitter=new SseEmitter(60_000L);
        final long opened=System.nanoTime();
        String revision;
        Connection(UUID user) { this.user=user; }
    }
    public SseEmitter open(UUID user) {
        var connection=new Connection(user); UUID id=UUID.randomUUID();
        connection.emitter.onCompletion(() -> connections.remove(id));
        connection.emitter.onTimeout(() -> connections.remove(id));
        connection.emitter.onError(error -> connections.remove(id));
        synchronized(connection) {
            send(connection); connections.put(id,connection);
        }
        return connection.emitter;
    }
    @Scheduled(fixedDelayString="${seatlock.notifications.stream-delay-ms:1000}")
    public void refresh() {
        connections.forEach((id,connection) -> {
            synchronized(connection) {
                try {
                    // Reconnect periodically so authentication and token expiration are checked again.
                    if(System.nanoTime()-connection.opened>55_000_000_000L) {
                        connections.remove(id); connection.emitter.complete(); return;
                    }
                    send(connection);
                } catch(RuntimeException failure) {
                    connections.remove(id); connection.emitter.completeWithError(new IllegalStateException("Notification stream closed"));
                }
            }
        });
    }
    private void send(Connection connection) {
        var state=service.state(connection.user);
        try {
            if(!state.revision().equals(connection.revision)) {
                connection.emitter.send(SseEmitter.event().name("notifications-changed").id(state.revision()).data(state));
                connection.revision=state.revision();
            } else connection.emitter.send(SseEmitter.event().comment("keep-alive"));
        } catch(IOException failure) { throw new IllegalStateException("Notification stream disconnected"); }
    }
}

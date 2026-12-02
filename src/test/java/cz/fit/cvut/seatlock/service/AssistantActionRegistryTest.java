package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.AssistantAction;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;

class AssistantActionRegistryTest {
    private final AssistantActionRegistry.Command command = new AssistantActionRegistry.Command(
            AssistantAction.Type.MORE_ORDERS, null, null, 5, 5, "Show more orders", "en");

    @Test
    void expiresIssuedCommandsAfterThirtyMinutes() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-01-01T12:00:00Z"));
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneId.of("UTC"); }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return now.get(); }
        };
        var registry = new AssistantActionRegistry(clock);
        var action = registry.issue("user:chat", command, "More");
        assertThat(registry.get("user:chat", action.id())).isEqualTo(command);
        now.updateAndGet(time -> time.plus(Duration.ofMinutes(30)));
        assertThat(registry.get("user:chat", action.id())).isNull();
    }

    @Test
    void retainsAtMost128CommandsPerConversation() {
        var registry = new AssistantActionRegistry();
        var oldest = registry.issue("user:chat", command, "More");
        for (int i = 0; i < 128; i++) {
            registry.issue("user:chat", command, "More");
        }
        assertThat(registry.get("user:chat", oldest.id())).isNull();
    }
}

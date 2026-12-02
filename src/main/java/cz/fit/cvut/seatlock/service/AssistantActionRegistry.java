package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.dto.AssistantAction;
import cz.fit.cvut.seatlock.dto.OrderSearchFilter;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** Issued commands are bound to a principal and conversation; no command is parsed from client text. */
final class AssistantActionRegistry {
    private static final int MAX_ACTIONS_PER_CONVERSATION = 128;
    private static final int MAX_CONVERSATIONS = 1000;
    private static final Duration LIFETIME = Duration.ofMinutes(30);
    private final Map<String, Map<String, Entry>> conversations = new LinkedHashMap<>(16, 0.75f, true);
    private final Clock clock;

    AssistantActionRegistry() { this(Clock.systemUTC()); }
    AssistantActionRegistry(Clock clock) { this.clock = clock; }
    private record Entry(Command command, Instant expiresAt) {}

    record Command(AssistantAction.Type type, UUID eventId, ActivitySearchRequest search,
                   int offset, int limit, String question, String language, OrderSearchFilter orderFilter, boolean pastOrders) {
        Command(AssistantAction.Type type, UUID eventId, ActivitySearchRequest search,
                int offset, int limit, String question, String language, OrderSearchFilter orderFilter) {
            this(type, eventId, search, offset, limit, question, language, orderFilter, false);
        }
        Command(AssistantAction.Type type, UUID eventId, ActivitySearchRequest search,
                int offset, int limit, String question, String language) {
            this(type, eventId, search, offset, limit, question, language, null);
        }
    }

    synchronized AssistantAction issue(String conversationKey, Command command, String label) {
        String id = UUID.randomUUID().toString();
        Instant now = clock.instant();
        conversations.values().forEach(commands -> commands.values().removeIf(entry -> !now.isBefore(entry.expiresAt())));
        conversations.values().removeIf(Map::isEmpty);
        Map<String, Entry> commands = conversations.computeIfAbsent(conversationKey, key -> new LinkedHashMap<>());
        commands.put(id, new Entry(command, now.plus(LIFETIME)));
        while (commands.size() > MAX_ACTIONS_PER_CONVERSATION) {
            commands.remove(commands.keySet().iterator().next());
        }
        while (conversations.size() > MAX_CONVERSATIONS) {
            conversations.remove(conversations.keySet().iterator().next());
        }
        return new AssistantAction(id, command.type(), AssistantAction.Kind.SEND_MESSAGE, label, command.question());
    }

    synchronized Command get(String conversationKey, String id) {
        Map<String, Entry> commands = conversations.get(conversationKey);
        if (commands == null) {
            return null;
        }
        Entry entry = commands.get(id);
        if (entry == null || !clock.instant().isBefore(entry.expiresAt())) {
            commands.remove(id);
            return null;
        }
        return entry.command();
    }
}

package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.AssistantAction;
import cz.fit.cvut.seatlock.dto.AssistantAnswer;
import cz.fit.cvut.seatlock.dto.AssistantEventCard;
import cz.fit.cvut.seatlock.dto.AssistantStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Server-owned button labels, display questions and commands. No client text is executed as a command. */
final class AssistantActions {
    private final AssistantActionRegistry registry = new AssistantActionRegistry();

    AssistantActionRegistry.Command get(String key, String id) {
        return registry.get(key, id);
    }

    static String language(Locale locale) {
        return switch (locale.getLanguage()) { case "cs" -> "cs"; case "sk" -> "sk"; default -> "en"; };
    }

    AssistantAnswer decorate(String answer, String conversationId, String key, AssistantCardCollector cards,
                             AssistantStatus status, String language) {
        if (status != AssistantStatus.OK) {
            return new AssistantAnswer(answer, conversationId, cards.cards(), cards.hasMore(), status, cards.orderCards());
        }
        List<AssistantEventCard> events = cards.cards().stream().map(card -> card.withActions(List.of(
                eventAction(key, card, AssistantAction.Type.EVENT_DETAILS, language),
                eventAction(key, card, AssistantAction.Type.HOW_TO_BUY, language)))).toList();
        List<AssistantAction> actions = new ArrayList<>();
        for (AssistantActionRegistry.Command continuation : cards.continuations(language, "")) {
            String label = label(continuation.type(), language);
            var command = new AssistantActionRegistry.Command(continuation.type(), null, continuation.search(),
                    continuation.offset(), continuation.limit(), label, language, continuation.orderFilter(), continuation.pastOrders());
            actions.add(registry.issue(key, command, label));
        }
        if (cards.hasSearchContext()) {
            actions.add(inputAction(AssistantAction.Type.CHANGE_CITY, language));
            actions.add(inputAction(AssistantAction.Type.CHANGE_DATES, language));
        }
        return new AssistantAnswer(answer, conversationId, events, cards.hasMore(), status, cards.orderCards(), actions);
    }

    private AssistantAction eventAction(String key, AssistantEventCard card, AssistantAction.Type type, String language) {
        String question = label(type, language) + ": " + card.name();
        var command = new AssistantActionRegistry.Command(type, card.eventId(), null, 0, 1, question, language);
        return registry.issue(key, command, label(type, language));
    }

    private AssistantAction inputAction(AssistantAction.Type type, String language) {
        String question = switch (type) {
            case CHANGE_CITY -> text(language, "Change the city to ", "Změň město na ", "Zmeň mesto na ");
            case CHANGE_DATES -> text(language, "Change the date range to ", "Změň období na ", "Zmeň obdobie na ");
            default -> throw new IllegalArgumentException("Not an input action");
        };
        return new AssistantAction(UUID.randomUUID().toString(), type, AssistantAction.Kind.FILL_INPUT,
                label(type, language), question);
    }

    static String label(AssistantAction.Type type, String language) {
        return switch (type) {
            case MORE_EVENTS -> text(language, "Show more events", "Zobrazit další akce", "Zobraziť ďalšie podujatia");
            case MORE_FAVORITES -> text(language, "Show more favorites", "Zobrazit další oblíbené", "Zobraziť ďalšie obľúbené");
            case MORE_ORDERS -> text(language, "Show more orders", "Zobrazit další objednávky", "Zobraziť ďalšie objednávky");
            case CHANGE_CITY -> text(language, "Change city", "Změnit město", "Zmeniť mesto");
            case CHANGE_DATES -> text(language, "Change dates", "Změnit období", "Zmeniť obdobie");
            case EVENT_DETAILS -> text(language, "More details", "Podrobnosti", "Podrobnosti");
            case HOW_TO_BUY -> text(language, "How to buy", "Jak koupit", "Ako kúpiť");
        };
    }

    static String reply(AssistantAction.Type type, boolean empty, String language) {
        if (empty) {
            return text(language, "No matching items remain. Try changing the filters or make a new request.",
                    "Žádné další výsledky. Zkuste změnit filtry nebo zadat nový dotaz.",
                    "Žiadne ďalšie výsledky. Skúste zmeniť filtre alebo zadať nový dotaz.");
        }
        return switch (type) {
            case HOW_TO_BUY -> text(language,
                    "Open the event using the link in the card, choose seats on the seat map, then press Buy. Current availability is shown on the seat map.",
                    "Otevřete akci odkazem v kartě, vyberte místa na mapě sálu a klikněte na Buy. Aktuální dostupnost najdete na mapě sálu.",
                    "Otvorte podujatie odkazom v karte, vyberte miesta na mape sály a kliknite na Buy. Aktuálnu dostupnosť nájdete na mape sály.");
            case EVENT_DETAILS -> text(language, "Here are the event details.", "Zde jsou podrobnosti akce.", "Tu sú podrobnosti podujatia.");
            case MORE_ORDERS -> text(language, "Here are more of your orders.", "Zde jsou vaše další objednávky.", "Tu sú vaše ďalšie objednávky.");
            case MORE_FAVORITES -> text(language, "Here are more of your favorite events.", "Zde jsou další oblíbené akce.", "Tu sú ďalšie obľúbené podujatia.");
            default -> text(language, "Here are more matching events.", "Zde jsou další odpovídající akce.", "Tu sú ďalšie zodpovedajúce podujatia.");
        };
    }

    private static String text(String language, String en, String cs, String sk) {
        return switch (language) { case "cs" -> cs; case "sk" -> sk; default -> en; };
    }
}

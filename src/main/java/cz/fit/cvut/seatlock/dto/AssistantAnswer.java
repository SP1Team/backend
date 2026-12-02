package cz.fit.cvut.seatlock.dto;

import java.util.List;
import java.util.Objects;

public record AssistantAnswer(
        String answer,
        String conversationId,
        List<AssistantEventCard> cards,
        boolean hasMoreCards,
        AssistantStatus status,
        List<AssistantOrderCard> orderCards,
        List<AssistantAction> actions
) {
    public AssistantAnswer {
        cards = List.copyOf(cards);
        orderCards = List.copyOf(orderCards);
        actions = List.copyOf(actions);
        Objects.requireNonNull(status, "status");
    }

    public AssistantAnswer(String answer, String conversationId) {
        this(answer, conversationId, AssistantStatus.OK);
    }

    public AssistantAnswer(String answer, String conversationId, AssistantStatus status) {
        this(answer, conversationId, List.of(), false, status, List.of());
    }

    public AssistantAnswer(String answer, String conversationId, List<AssistantEventCard> cards, boolean hasMoreCards) {
        this(answer, conversationId, cards, hasMoreCards, AssistantStatus.OK);
    }

    public AssistantAnswer(String answer, String conversationId, List<AssistantEventCard> cards,
                           boolean hasMoreCards, AssistantStatus status) {
        this(answer, conversationId, cards, hasMoreCards, status, List.of());
    }

    public AssistantAnswer(String answer, String conversationId, List<AssistantEventCard> cards,
                           boolean hasMoreCards, AssistantStatus status, List<AssistantOrderCard> orderCards) {
        this(answer, conversationId, cards, hasMoreCards, status, orderCards, List.of());
    }
}

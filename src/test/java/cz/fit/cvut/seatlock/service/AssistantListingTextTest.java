package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.AssistantEventCard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AssistantListingTextTest {

    private final List<AssistantEventCard> cards = List.of(card("Fresh Perspectives Gallery"), card("Raw Power Rock"));

    @Test
    void removesTheScreenshotListingIncludingWrappedLines() {
        String answer = """
                I found 2 events in Amsterdam in May 2026:

                - **Fresh Perspectives Gallery** — 10 May, 13:00–
                15:00, Ziggo Dome (Art)
                - **Raw Power Rock** — 17 May, 12:00–14:00,
                Ziggo Dome (Rock)

                Want details or free seats for either one?
                """;

        assertThat(compact(answer)).isEqualTo("I found 2 events in Amsterdam in May 2026:\n\n"
                + "Want details or free seats for either one?");
    }

    @Test
    void keepsIntroductionWhenListStartsWithoutBlankLine() {
        assertThat(compact("**Here are two events:**\n- Fresh Perspectives Gallery\n- Raw Power Rock"))
                .isEqualTo("Here are two events:");
    }

    @Test
    void removesNumberedListsAndMarkdownLinks() {
        assertThat(compact("Here are two events.\n\n1. [First](" + cards.getFirst().url() + ")\n"
                + "2) Raw Power Rock — 17 May\n\nWould you like details?"))
                .isEqualTo("Here are two events.\n\nWould you like details?");
    }

    @Test
    void removesTableDuplicatingCards() {
        assertThat(compact("Here are two events.\n\n| Event | Date |\n|---|---|\n"
                + "| Fresh Perspectives Gallery | 10 May |\n| Raw Power Rock | 17 May |"))
                .isEqualTo("Here are two events.");
    }

    @Test
    void keepsUnrelatedGuidance() {
        assertThat(compact("Here are two events.\n\n- Fresh Perspectives Gallery\n"
                + "- Raw Power Rock\n- Open a card to choose seats."))
                .isEqualTo("Here are two events.\n\n- Open a card to choose seats.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "cs", "sk"})
    void listOnlyAnswersRemainNonEmptyForExistingClients(String language) {
        String result = AssistantListingText.compact("- Fresh Perspectives Gallery\n- Raw Power Rock",
                cards, Locale.forLanguageTag(language));

        assertThat(result).isNotBlank().doesNotContain("Fresh Perspectives Gallery", "Raw Power Rock", "**");
    }

    private String compact(String text) {
        return AssistantListingText.compact(text, cards, Locale.ENGLISH);
    }

    private static AssistantEventCard card(String name) {
        UUID id = UUID.randomUUID();
        return new AssistantEventCard("event", id, name, "2026-05-10", "13:00", "15:00", "Ziggo Dome",
                "Amsterdam", null, AssistantEventCard.eventUrl(id));
    }
}

package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.AssistantCardReference;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Removes listings represented by cards, preserving introductions and follow-ups. */
final class AssistantListingText {

    private static final Pattern LIST_ITEM = Pattern.compile("(?m)^\\h*(?:[-*+]\\h+|\\d+[.)]\\h+)");

    private AssistantListingText() {}

    static String compact(String answer, List<? extends AssistantCardReference> cards, Locale locale) {
        List<String> kept = new ArrayList<>();
        for (String paragraph : answer.replace("\r\n", "\n").replace('\r', '\n').split("\n\\s*\n")) {
            var matcher = LIST_ITEM.matcher(paragraph);
            List<Integer> starts = new ArrayList<>();
            while (matcher.find()) {
                starts.add(matcher.start());
            }
            if (starts.isEmpty()) {
                keepUnlessCardListing(paragraph, cards, kept);
            } else {
                keepUnlessCardListing(paragraph.substring(0, starts.getFirst()), cards, kept);
                for (int index = 0; index < starts.size(); index++) {
                    int end = index + 1 < starts.size() ? starts.get(index + 1) : paragraph.length();
                    keepUnlessCardListing(paragraph.substring(starts.get(index), end), cards, kept);
                }
            }
        }
        String result = String.join("\n\n", kept);
        if (!result.isBlank()) {
            return result;
        }
        // Existing clients require a non-empty answer, even when the model supplied only a list.
        return switch (locale.getLanguage()) {
            case "cs" -> "Podrobnosti najdete na kartách níže.";
            case "sk" -> "Podrobnosti nájdete na kartách nižšie.";
            default -> "See the cards below.";
        };
    }

    private static void keepUnlessCardListing(String text, List<? extends AssistantCardReference> cards, List<String> kept) {
        String plain = text.replace("**", "").replace("__", "").replace("`", "").toLowerCase(Locale.ROOT);
        for (AssistantCardReference card : cards) {
            if (plain.contains(card.name().toLowerCase(Locale.ROOT)) || plain.contains(card.referenceId().toString())) {
                return;
            }
        }
        String trimmed = text.replace("**", "").replace("__", "").replace("`", "").strip();
        if (!trimmed.isEmpty()) {
            kept.add(trimmed);
        }
    }
}

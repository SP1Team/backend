# Seatlock assistant: follow-up buttons

Server-side implementation is ready. Implement the frontend changes below; the frontend has not
been modified by the backend agent. The API remains `POST http://localhost:8080/graphql`, JSON,
cookie authentication (`credentials: "include"`). Keep existing transport/GraphQL error handling.

## Required API selection

```graphql
mutation AskAssistant($question: String!, $conversationId: String!, $actionId: ID) {
  askAssistant(question: $question, conversationId: $conversationId, actionId: $actionId) {
    answer
    conversationId
    status
    hasMoreCards
    actions { ...AssistantActionFields }
    cards {
      type eventId name date startTime endTime hallName city description url
      actions { ...AssistantActionFields }
    }
    orderCards {
      type orderId name date startTime endTime hallName city
      seats { rowNumber seatNumber }
      totalPrice orderStatus url
    }
  }
}
fragment AssistantActionFields on AssistantAction {
  id type kind label question
}
```

The new fields are arrays, never `null`; all five action fields are non-null. `id` is an opaque
server-issued identifier, not an event ID and not a route. Do not construct it or parse its contents.
`question` remains required, non-blank and at most 2000 characters; `conversationId` is non-blank,
at most 64; optional `actionId` must be 1–64 characters. Omit it for normal messages. Original queries
without the new selection/argument continue to work.

```ts
type AssistantAction = {
  id: string;
  type: 'MORE_EVENTS' | 'MORE_FAVORITES' | 'MORE_ORDERS'
    | 'CHANGE_CITY' | 'CHANGE_DATES' | 'EVENT_DETAILS' | 'HOW_TO_BUY';
  kind: 'SEND_MESSAGE' | 'FILL_INPUT';
  label: string;
  question: string;
};
// Add actions: AssistantAction[] to both AssistantAnswer and AssistantEventCard.
// AssistantOrderCard is unchanged.
```

## Required UI behavior

1. Render `answer` once and each card once. Render top-level `actions` under the latest assistant
   response. Render `cards[i].actions` inside that event card. Preserve the visible event link
   (`/event/{eventId}/seatmap`) and order link (`/my-orders/{orderId}`); buttons supplement navigation.
2. `FILL_INPUT`: copy `question` into the input, focus it, place the caret at the end and let the
   visitor finish the city/date range. Do not send a request or add a user message on click.
   Submit the edited text as a normal message, without `actionId`.
3. `SEND_MESSAGE`: append `question` as the visible user message and send
   `{ question: action.question, conversationId: currentConversationId, actionId: action.id }`.
   Never send the event UUID as `actionId`. The server obtains the event/filter/user context itself;
   altering `question` does not alter the command.
4. Disable all send actions while a request is pending, including rapid double clicks. Keep the
   existing loading/error state and prevent simultaneous text/action submissions. Remove or disable
   the latest global actions on the next submission; do not restore obsolete pagination controls.
5. Replace the client-created “Show more” prompt/button with server actions. `hasMoreCards` remains
   informative; do not generate a second continuation button from it. Mixed lists can have both a
   `MORE_EVENTS` and `MORE_ORDERS` action; render each with its own label.
6. Preserve action IDs with the response/card they belong to. Clear the conversation and actions on
   new chat, sign-in, sign-out or account switch, following the existing identity-reset flow. Do not
   copy actions to a new conversation or persist them as reusable global commands.
7. Respect `status`: normal `OK` actions are actionable; keep existing `AUTH_REQUIRED`,
   `AI_UNAVAILABLE` and `ERROR` UI. An expired/invalid/foreign action returns `ERROR` and empty arrays.
   Show its answer, invalidate the clicked control and allow a fresh typed question. Do not
   automatically retry it or silently resubmit its display text without the action ID.
8. Use `label` for button text. Send `Accept-Language: en`, `cs` or `sk` according to the interface
   language; other locales fall back to English. A frontend translation by `type` is also allowed,
   but keep the original `id`/`question` in send requests. On mobile, allow buttons to wrap without
   horizontal overflow; maintain accessible focus and pending/disabled states.

## Action semantics

| Type | Kind | Placement and result |
| --- | --- | --- |
| `MORE_EVENTS` | `SEND_MESSAGE` | Global; next search page with the same exact filters |
| `MORE_FAVORITES` | `SEND_MESSAGE` | Global; next page of the signed-in user's favorites |
| `MORE_ORDERS` | `SEND_MESSAGE` | Global; next page of the signed-in user's saved past/upcoming order list, preserving city/category/dates |
| `CHANGE_CITY` | `FILL_INPUT` | Global after search, including no matches; editable city question |
| `CHANGE_DATES` | `FILL_INPUT` | Global after search, including no matches; editable date-range question |
| `EVENT_DETAILS` | `SEND_MESSAGE` | Per event; expanded card with description (which can still be null) |
| `HOW_TO_BUY` | `SEND_MESSAGE` | Per event; website purchase instructions plus that event's card/link |

Details/buying/continuation actions execute existing read services directly, without calling the
LLM. They do not purchase, reserve, change data, promise adjacent seats or guarantee live availability.
Details currently expands the existing card fields/description; it does not introduce performers,
ticket-price or seat-map fields into the card schema.

## Request/response examples

Normal search variables (the message remains ordinary user text):

```json
{
  "question": "Find concerts in Amsterdam from May 10 to May 27, 2027",
  "conversationId": "web-chat-example"
}
```

Illustrative response excerpt; IDs must always come from a real response:

```json
{
  "actions": [
    {
      "id": "opaque-next-page-id",
      "type": "MORE_EVENTS",
      "kind": "SEND_MESSAGE",
      "label": "Show more events",
      "question": "Show more events"
    },
    {
      "id": "opaque-fill-id",
      "type": "CHANGE_CITY",
      "kind": "FILL_INPUT",
      "label": "Change city",
      "question": "Change the city to "
    }
  ]
}
```

Clicking the first action sends variables:

```json
{
  "question": "Show more events",
  "conversationId": "web-chat-example",
  "actionId": "opaque-next-page-id"
}
```

Clicking `CHANGE_CITY` makes no request. Completing it as `Change the city to Prague` submits that
text without `actionId`. A per-event details action follows the same send protocol with its own ID
and question, e.g. `More details: Raw Power Rock`.

Expired/invalid action response (when all fields above are selected):

```json
{
  "data": {
    "askAssistant": {
      "answer": "This action has expired. Please send a new message.",
      "conversationId": "web-chat-example",
      "status": "ERROR",
      "hasMoreCards": false,
      "cards": [],
      "orderCards": [],
      "actions": []
    }
  }
}
```

Action commands last 30 minutes from issuance. A restart loses them, and bounded cache eviction can
invalidate them earlier (128 commands per conversation, 1000 conversations). They share the chat's
principal/conversation scope. Successful actions add one user and one assistant message to the same
20-message memory window. Repeating a command reads its saved page again and can add another chat
turn, so avoid automatic retries. Current catalogue data may change between pages; the API does not
maintain a frozen search snapshot.

## Frontend acceptance checks

- Search with more than five matches: five cards, correct per-card buttons and a single continuation.
  Continue: same filters, next page, no skipped hidden results; no continuation on the last page.
- Mixed event/order response: continuation buttons distinguish both lists and continue after their
  actually visible cards. Favorites paginate through `MORE_FAVORITES`.
- Details and buying on the second card always reference that event even after another search.
  Description expands in the card; the response does not duplicate the listing in text.
- City/date buttons only edit/focus the composer. After editing and submitting, no old `actionId`
  remains in the payload. Empty searches still offer these input controls.
- Pending requests prevent double sends. Retry/error handling does not silently convert commands
  into LLM prompts. New chat and auth changes clear old controls and private messages.
- Test an invented action ID: `ERROR`, empty actions/cards, usable input afterward. Test CS/SK/EN
  labels, narrow mobile layout and keyboard activation.

Backend automated tests cover exact filters/offsets, mixed-list budgets, event binding, no model
calls for actions, account/conversation isolation, unknown/expired IDs, memory bounds, languages,
empty/error states, GraphQL schema and optional argument dispatch. Frontend UI work remains to do.

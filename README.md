## Development Environment & Database Setup

This project uses **jOOQ** for type-safe SQL and **Liquibase** for database migrations. Since the generated jOOQ classes are derived from the database schema, they are not stored in the repository (excluded via `.gitignore`).

Every developer must generate these classes locally after cloning the project or when the database schema changes.

### 📋 Prerequisites
* **Java 21**
* **Maven 3.9+**
* **Docker (or OrbStack) & Docker Compose**

### 🚀 Getting Started

Follow these steps to sync your local environment with the current database schema:

1.  **Start the Database** Spin up the PostgreSQL container in the background:
    ```bash
    docker-compose up -d db
    ```

2.  **Run Database Migrations** Apply all Liquibase changelogs to your local instance:
    ```bash
    mvn liquibase:update
    ```

3.  **Generate jOOQ Sources** Scan the database schema and generate Java DSL classes:
    ```bash
    mvn generate-sources
    ```

### 🖥 IDE Integration (IntelliJ IDEA / VS Code)
After running the generation command, your IDE might still highlight jOOQ classes in red. To fix this:
1.  Right-click on the project root -> **Maven** -> **Reload Project**.
2.  If the folder `target/generated-sources/jooq` is not recognized, right-click it -> **Mark Directory as** -> **Generated Sources Root**.

---

### 🔄 Workflow: Adding Database Changes
When you need to modify the database (add a table or a column):
1.  Create a new XML changeset in `src/main/resources/db/changelog/v2.0/`.
2.  Include the new file in `changelog-master.xml`.
3.  Execute `mvn liquibase:update` followed by `mvn generate-sources`.
4.  Your Java code is now aware of the new schema changes!

---

## Event search date filters

`searchActivities(input: SearchInput!)` accepts date strings in `yyyy-MM-dd` format.
Use `dateFrom` and `dateTo` for an inclusive date range, optionally combined with `city`, `category`
and `text`. Omit unused filters (or pass `null`); do not send timestamps or empty date strings.

```graphql
query {
  searchActivities(input: {city: "Amsterdam", dateFrom: "2026-05-10", dateTo: "2026-05-27"}) {
    id
    name
    date
    hall { name city }
  }
}
```

The only range fields are `dateFrom` and `dateTo`; `from` and `to` are not supported and are rejected
by GraphQL validation. Reversed ranges are rejected with a GraphQL `BAD_REQUEST` error.
A valid search without matches returns an empty list.

## 🤖 AI assistant (Spring AI)

The application ships an in-app assistant built on [Spring AI](https://spring.io/projects/spring-ai).
It answers questions about events, prices, seat availability and the signed-in user's orders, and it
never changes data on its own.

### Switching it on

The assistant is **off by default**: without an API key the mutation answers with a short "not
configured" message, and the application starts without any network access. Enable it with
environment variables:

```bash
export OPENROUTER_API_KEY='sk-or-...'          # OpenRouter API key
export OPENROUTER_MODEL='openai/gpt-4o-mini'   # optional, this is the default
```

`OPENROUTER_MODEL` accepts an OpenRouter model ID in `provider/model` form. Choose a model that
supports tool calling, since the assistant uses tools to read Seatlock data. The default is
`openai/gpt-4o-mini`; temperature is `0.2`.

Requests go to `https://openrouter.ai/api/v1` using Spring AI's OpenAI-compatible client, so the
internal configuration prefix remains `spring.ai.openai`. No OpenAI API key is needed. See the
[OpenRouter API documentation](https://openrouter.ai/docs/api/api-reference/chat/send-chat-completion-request).
Docker Compose forwards both `OPENROUTER_API_KEY` and `OPENROUTER_MODEL` to the application.
Keep the key on the backend only.

### Local startup with Docker Compose

Start Docker Desktop or OrbStack, then run from the repository root:

```bash
export OPENROUTER_API_KEY='sk-or-...'
export OPENROUTER_MODEL='openai/gpt-4o-mini'
docker network inspect app-network >/dev/null 2>&1 || docker network create app-network
docker compose up --build -d
docker compose logs -f app
```

Compose loads database settings from `database_local.env` and JWT/CORS settings from `security.env`.
It starts PostgreSQL, Elasticsearch and the Java backend. Liquibase migrations run on application
startup. The frontend origin in `security.env` should be `FRONTEND_URL=http://localhost:3000`.

Local addresses:

* GraphQL: `http://localhost:8080/graphql`
* GraphiQL: `http://localhost:8080/graphiql`
* PostgreSQL: `localhost:55434`
* Elasticsearch: `http://localhost:9200`
* Java gRPC server: `localhost:9090` when running Java on the host (Compose does not publish it).

Stop the stack with `docker compose down`. PostgreSQL and Elasticsearch data remain in volumes.
For live seat reservations, also start the Go socket service and Redis in the same Docker network:

```bash
cd /Users/test/Documents/GoProjects/seatlock_sockets
docker compose up --build -d
docker compose logs -f seatlock-ws
```

Its `.env` must define `JWT_SECRET` with the same Base64 value as `SECURITY_JWT_SECRET` in the Java
backend's `security.env`. Go connects to Java at `seatlock-api:9090` over `app-network`, so publishing
port 9090 on the host is unnecessary. Go listens on `http://localhost:8081` (WebSocket route `/ws`)
and Redis on `localhost:6379`. The current assistant does not query Go or Redis. Stop this stack
with `docker compose down` from the Go repository.

Until a key is configured the mutation still works and answers
"The AI assistant is not switched on for this server yet. Please use the event search instead."

### GraphQL API

```graphql
mutation Ask {
  askAssistant(question: "Máte v Praze v květnu nějaký jazzový koncert?", conversationId: "3f1c9a54-...") {
    answer
    conversationId
    status
    hasMoreCards
    cards {
      type
      eventId
      name
      date
      startTime
      endTime
      hallName
      city
      description
      url
    }
    orderCards {
      type
      orderId
      name
      date
      startTime
      endTime
      hallName
      city
      seats { rowNumber seatNumber }
      totalPrice
      orderStatus
      url
    }
  }
}
```

`conversationId` is generated by the client (one UUID per chat window). The server keeps the last 20
messages of a conversation in memory, keyed by the signed-in user **and** that id, so two users can
never share a conversation. The field is public: anonymous visitors can browse events, while tools
that read personal data answer "please sign in".

### Assistant response status

Select the non-null GraphQL enum `status: AssistantStatus!` alongside `answer`, `conversationId`,
`cards`, `orderCards` and `hasMoreCards`. Existing clients that do not select `status` continue to work.

| Status | Server meaning | Suggested client behavior |
| --- | --- | --- |
| `OK` | The request completed, including an empty result or no upcoming orders/favourites | Render the answer and any cards |
| `AUTH_REQUIRED` | A personal-data tool required a signed-in user, but none was available | Render the answer/cards and offer a sign-in button |
| `AI_UNAVAILABLE` | AI is not configured, or the provider SDK reported an API/network/timeout failure | Show an unavailable state with a manual retry option |
| `ERROR` | A tool reported a failure/invalid argument, the model returned empty text, or an unexpected server exception occurred | Show the answer and a recoverable error state; preserve any useful cards |

The server determines status from tool execution and exceptions, never by parsing the model's text.
Tools set `AUTH_REQUIRED` only after checking the current authentication; neither the model nor the
client can choose a user ID. An expired/invalid cookie can therefore lead to `AUTH_REQUIRED`, just
like an anonymous request. Merely mentioning signing in in a normal answer does not set this status.

A mixed request may return public event cards with `AUTH_REQUIRED` when its personal-data portion
requires login. A reported tool error takes priority over an authentication requirement. A provider
failure or an unexpected exception that aborts the response returns empty cards and `hasMoreCards: false`.
Status belongs to one response and does not carry over to later messages.

These are application statuses in `data.askAssistant`, normally delivered with HTTP 200, not HTTP
401/503/500 codes. Continue handling transport errors and GraphQL `errors` separately (for example,
invalid mutation arguments do not return an `AssistantAnswer`). Do not infer a status from `answer`.
Automatic retries are not idempotent; use an explicit user retry. After sign-in/out or account changes,
start a new conversation ID and clear the displayed private conversation as in the existing auth flow.

Example response for an anonymous request that invokes the orders/favourites tool (answer wording varies):

```json
{
  "data": {
    "askAssistant": {
      "answer": "Please sign in to view your orders.",
      "conversationId": "example-conversation",
      "status": "AUTH_REQUIRED",
      "cards": [],
      "hasMoreCards": false
    }
  }
}
```

### Event cards contract

The response includes `cards: [AssistantEventCard!]!` and `hasMoreCards: Boolean!` in addition to
`answer` and `conversationId`. Select `cards` to display event results: `answer` is intentionally a
short introduction, not a fallback text listing of all cards.

Cards are built on the server from tool results, not parsed from model-generated text. This version
returns event cards for search, favourites, event details and seat availability. Upcoming orders
are returned separately in `orderCards` (see below), preserving the existing event card schema.
Each card has these fields:

| Field | GraphQL type | Meaning |
| --- | --- | --- |
| `type` | `String!` | Always `event` in this version |
| `eventId` | `ID!` | Event UUID; use as the card key |
| `name` | `String!` | Event name |
| `date` | `String!` | Event-local calendar date, `yyyy-MM-dd` |
| `startTime`, `endTime` | `String` | Event-local time, `HH:mm`; nullable |
| `hallName`, `city` | `String` | Venue name and city; nullable |
| `description` | `String` | Present when event details were requested, otherwise null |
| `url` | `String!` | Relative frontend URL, `/event/{eventId}/seatmap` |

Render a compact text card with a mandatory visible link using `url`. There are no images or currency
fields. Preserve the event's calendar date and local time; do not convert them to the visitor's time
zone or add an inferred zone label. Relative URLs keep navigation on the frontend origin and work
with its existing cookie-based sign-in flow.
When event cards are present, Markdown links in the accompanying text are also normalized to the
corresponding server card URLs; destinations that cannot be matched to a returned card are removed.

Search and favourites normally show five cards. Their tool arguments allow an explicit larger
`limit`, capped at eight, and an `offset` to show the next page. These are internal tool arguments,
not new GraphQL mutation arguments. `hasMoreCards` is true when additional matches are available;
the UI can offer to ask the assistant for more. No exact total or cursor is exposed to the client.

Cards are deduplicated by event ID and limited across the whole answer. A detail or seat lookup
focuses the cards on the requested events instead of unrelated discovery search hits. Card IDs and
their display order are included in server chat memory, so follow-ups such as "the second event"
retain context without repeating all card fields in `answer`. Cards themselves belong only to the
current response and are not automatically repeated on the next message.

For successful event/favourite listings the server removes repeated event lists, numbered lists
and tables from `answer`, retaining the introduction and follow-up guidance. A non-empty caption
is returned even if the model generated only a list. Event details/seat explanations, order details
and authentication/error guidance are preserved. The client should render `answer` once and render
`cards` once; do not construct another text listing from the cards.

No matches, missing AI configuration and AI failure return empty card arrays and `hasMoreCards: false`.
Personal favourites are still read only after resolving the authenticated user on the server.

### Follow-up actions (frontend integration)

`AssistantAnswer.actions: [AssistantAction!]!` contains conversation buttons; each event card also has
`actions: [AssistantAction!]!`. Select both explicitly. All action fields (`id: ID!`,
`type: AssistantActionType!`, `kind: AssistantActionKind!`, `label: String!`, `question: String!`)
are required. The mutation accepts an optional `actionId: ID`; existing text-only requests still work.

* `SEND_MESSAGE`: display `question` as a user message and send it with the issued `actionId` and the
  **same** `conversationId`. The server executes its stored command, not the client-supplied text.
* `FILL_INPUT`: put `question` into the input, focus it and let the visitor finish it. Do not send a
  request until submission; submit the resulting text without an `actionId`.
* `MORE_EVENTS`, `MORE_FAVORITES`, `MORE_ORDERS` replay the relevant list with the saved filters,
  page size and next offset after the cards actually shown. Mixed responses have separate continuation
  actions for events and orders. No continuation is returned after the last page.
* `CHANGE_CITY`, `CHANGE_DATES` are input actions returned for event searches, including empty results.
* `EVENT_DETAILS`, `HOW_TO_BUY` are per-event send actions bound to the exact event UUID. Details expands
  the card description; buying returns website instructions with the event card/link. These actions
  do not call the model, book seats, buy tickets or check live reservations.

Action labels/questions use the request locale (`Accept-Language: en`, `cs` or `sk`, default `en`).
The language is retained with the command. Clients may translate button labels by `type` but must
send the original `question` and opaque `id` for send actions. Keep the existing event/order links.
Server replies remain a short caption plus cards, without duplicating event lists in text.

Commands are bound to the authenticated user (or anonymous scope) and conversation. They expire
30 minutes after issuance, on process restart, or earlier on bounded-cache eviction (128 commands
per conversation, 1000 conversations). Invalid/expired/foreign action IDs return `status: ERROR`,
empty cards/actions and a short error, without falling back to an LLM request. New chat/auth changes
must discard old actions. All action operations are read-only; there is no automatic retry/idempotency
guarantee for the chat history. Each successful action adds a user/assistant pair to the same
20-message window. Pagination reads current data and is not a fixed snapshot of the catalogue.

The complete frontend-agent handoff, mutation, examples and acceptance checklist are in
[docs/assistant-follow-up-actions.md](docs/assistant-follow-up-actions.md).

### Order cards contract

`orderCards: [AssistantOrderCard!]!` contains the requested past or upcoming orders of the authenticated user. It is always
an array, including `[]` when there are no orders, no sign-in or a failed/disabled AI request. Event
cards remain in `cards`; their schema and existing queries are unchanged.

| Field | GraphQL type | Meaning |
| --- | --- | --- |
| `type` | `String!` | Always `order` |
| `orderId` | `ID!` | Order UUID; use as this card's key |
| `name`, `date` | `String!` | Event name and local calendar date (`yyyy-MM-dd`) |
| `startTime`, `endTime` | `String` | Event-local time (`HH:mm`); nullable |
| `hallName`, `city` | `String` | Venue and city; nullable |
| `seats` | `[AssistantOrderSeat!]!` | Seats sorted by row then seat number |
| `seats[].rowNumber`, `seats[].seatNumber` | `Int!` | Row and seat number |
| `totalPrice` | `Float!` | Order total; display without a currency symbol or inferred currency |
| `orderStatus` | `String!` | `NEW`, `PAID`, `CANCELLED` or `REFUNDED`; distinct from the assistant response `status` |
| `url` | `String!` | Relative frontend URL `/my-orders/{orderId}` |

One card represents one order. Two orders for the same event remain separate. Render a compact
card with a visible "Open order" link; there are no images or currency fields. The introduction
does not repeat the order list, seats or totals already in the cards.

The limit is shared across event and order cards: normally at most five combined, with a hard cap
of eight. Mixed responses reserve space for both types. `hasMoreCards` covers both arrays, including
results omitted to fit this shared budget. Ask the assistant for more orders using the same
conversation ID; internal `limit` and `offset` tool parameters handle pagination. The server records
the displayed order IDs, seats and next page offsets in that user's conversation memory.

The orders tool accepts no user/order ID from the model. It first lists orders by the authenticated
user, then reads each order's details with an additional database user predicate. Guests receive
`AUTH_REQUIRED` with no personal cards. A request that also searches public events may still return
those event cards. Failed order reads do not expose partially collected personal cards.
The existing `getOrderById` query used by the order page also requires a signed-in user and applies
the same owner predicate, so changing the linked order ID cannot read another account's order.

### Personal upcoming and past order filters

The internal AI tools `get_my_upcoming_orders` and `get_my_past_orders` accept optional `city`, `category`, `dateFrom`,
`dateTo`, `limit` (default 5, max 8) and `offset` (default 0). The authenticated user is resolved
on the server; neither the model nor client supplies a user ID.

Dates refer to the **event date**, not the purchase date. Boundaries are inclusive:

* `dateFrom: "2027-05"` alone (or `dateTo: "2027-05"` alone) means May 1–31.
* `dateFrom: "2027-05", dateTo: "2027-06"` means May 1–June 30, including intervening dates.
* `dateFrom: "2027-12", dateTo: "2028-01"` spans December 1–January 31 across years.
* Exact `yyyy-MM-dd` boundaries are also accepted. Reversed/invalid ranges produce `ERROR`
  without reading orders. Leap years and month lengths are expanded by `OrderSearchFilter`.

The model maps natural-language month names to ISO months with a year. With no year it is instructed
to choose the next occurrence with upcoming dates for future plans, or the latest occurrence with
past dates for history questions, or clarify ambiguous requests. City/category
names come from the existing list tools; SQL compares them case-insensitively as exact names.

Filtering happens in SQL with the owner and upcoming-date predicates, **before** the tool applies
offset/limit. Each detail read also checks ownership. `MORE_ORDERS` stores the normalized filters,
so the next page reuses the same city/category/dates without another model call. Typed follow-ups
also receive the filters in chat memory.

Past orders include events dated **before today**, newest first. Upcoming orders include today
and later, earliest first; both use the current date in `Europe/Prague`. Month boundaries and
city/category filters apply before pagination in either period. `MORE_ORDERS` retains the saved
past/upcoming choice as well as all filters, so continuing history cannot switch to future plans.
The card/action schema and HTTP endpoint are unchanged. Past orders describe purchase history;
they do not prove attendance. Cancelled/refunded statuses remain visible and must not be presented
as attended events or valid paid tickets.

There is **no additional HTTP endpoint**. The browser continues to call `POST /graphql`:

```graphql
mutation {
  askAssistant(
    question: "Show my concert orders in Prague for May and June 2027"
    conversationId: "orders-example"
  ) {
    answer status conversationId hasMoreCards
    actions { id type kind label question }
    orderCards {
      orderId name date startTime endTime hallName city
      seats { rowNumber seatNumber }
      totalPrice orderStatus url
    }
  }
}
```

The model internally invokes, for example:

```json
{
  "city": "Prague", "category": "Concert",
  "dateFrom": "2027-05", "dateTo": "2027-06",
  "limit": 5, "offset": 0
}
```

Frontend schemas and action behavior are unchanged. Test a single month, two months, an empty
range and pagination after a filtered result. No client-side filtering of order cards is required.

### What the bot can do

| Tool | Purpose |
| --- | --- |
| `search_activities` | full-text search plus date/city/category filters; 5 event cards by default, max 8, optional offset |
| `get_activity_details` | description, hall address, performers, ticket types, free seat count |
| `get_seat_availability` | unsold seats per row with ticket types and prices; temporary reservations are not checked |
| `list_cities` | cities that currently have events |
| `list_categories` | event categories |
| `get_my_upcoming_orders` | signed-in user's upcoming order cards filtered by city/category/event dates; default 5, max 8, optional offset |
| `get_my_past_orders` | signed-in user's past order cards with the same filters; newest first; default 5, max 8, optional offset |
| `get_my_favorite_activities` | signed-in user's favourites; 5 event cards by default, max 8, optional offset |

Tools are declared in `AssistantTools` with `@Tool`/`@ToolParam`; the system prompt in
`AssistantService` tells the model to answer only from tool output, never to invent ids or prices and
to hand payments back to the website UI.

### Deliberate limits (v1)

* **Read-only.** `checkout`, activity, hall and offer management are not exposed as tools, so a
  prompt injection cannot spend money or change the schedule.
* Tools never accept a user id; personal data always comes from `SecurityContextHolder`.
* Questions are limited to 2000 characters and conversation ids to 64; tool answers are truncated
  (5 cards by default, at most 8 across events, favourites and orders; 25 seat-map rows).
* Chat memory is in-process (`InMemoryChatMemoryRepository`): it is lost on restart and does not
  scale horizontally. Swap it for a persistent chat-memory repository when you need either.
* There is no rate limit yet. If the public endpoint gets expensive, add a limiter or require
  authentication for `askAssistant`.

### Iteration acceptance checks

The current iteration covers event/order cards, favourites, follow-ups, pagination, authentication
and structured response statuses. Live reservations, adjacent group seating and a separate scope
filter/rate limiter remain deferred.

* The assistant receives today's date and the current Saturday/Sunday weekend boundaries on every
  request, in `Europe/Prague`, for interpreting relative date questions. Event times remain local
  calendar values and are never converted by the card API.
* Follow-ups use IDs and display order stored with the cards, without rediscovering the event through
  a broad search that could change that order.
* `me` returns `null` without GraphQL errors for guests, and includes the stable `User.id` when selected
  for signed-in users. The client should use this identity to reset private chat state on auth changes.
* Seat counts are explicitly labelled unsold, rather than a live availability guarantee; temporary
  Redis reservations and a group sitting together cannot be confirmed by this version.

Offline verification (with locally generated jOOQ sources):

```bash
mvn -Djooq.codegen.skip=true '-Dtest=*Test' test
```

`AssistantDialogueSmokeTest` is skipped by default. To run its real-provider acceptance scenarios,
set `SEATLOCK_LIVE_ASSISTANT_TESTS=true` and `OPENROUTER_API_KEY` (optionally `OPENROUTER_MODEL`), then
run that test explicitly. It uses only invented events/orders and mocked data sources; it never
reads the application's database or real accounts. It checks English/Czech/Slovak dialogues,
5/8-card pagination, selected-event follow-ups, relative dates, personal cards and empty results.
It writes the dialogue transcript to `/private/tmp/seatlock-assistant-dialogue-acceptance.md`.

### Version note

Spring AI 2.x is the generation that supports Spring Boot 4; the project uses `spring-ai-bom:2.0.2`
(see `pom.xml`), which is built and tested against Spring Boot 4.1.x while the parent here is 4.0.2.
If you hit a `NoSuchMethodError` from Spring Framework during an assistant call, bump the
`spring-boot-starter-parent` version to 4.1.x - nothing else in the assistant depends on it.


## User moderation and socket enforcement

Apply Liquibase migration `v4.0/01-user-moderation.xml` through the existing startup migration mechanism.
Existing accounts default to `ACTIVE`. The immutable moderation audit deliberately has no foreign keys
to mutable accounts, so deleting an account does not erase the moderation history.

Set the **same strong, non-empty `SEATLOCK_INTERNAL_TOKEN`** in Java's existing `security.env` and the
socket project's existing `.env` (both are ignored by Git). Local IDE runs must receive it in their
environment too. No token is committed. Java authenticates all seat gRPC calls with this token;
Go authenticates the internal restriction delivery route with it and fails startup if it is missing.
Keep service traffic on the trusted private network; use TLS at the boundary when crossing an
untrusted network. Do not expose gRPC publicly. Rotate the shared token in both services together.

The Java Compose service sets `SOCKET_INTERNAL_URL=http://seatlock-ws:8081` by default; override it
when the socket service has a different private address. For host/IDE runs it defaults to
`http://localhost:8081`. The socket Compose service already uses `SPRING_GRPC_ADDR=seatlock-api:9090`.
The original Redis address, database variables, JWT secret and `app-network` remain required.

Deploy the database migration and **update every Go instance before enabling moderation clients**.
An old Go binary does not understand the Redis restriction gate and must not remain in rotation.
The new service also scans legacy `seat:*` reservations during the first ban cleanup, treating holds
without generation metadata as generation zero. Owner checks and the ban watermark prevent delayed
cleanup from deleting another owner's hold or a new hold after unban. Previously purchased SQL
seats are restored as purchased before a held Redis key is cleared. Unban never restores holds.

`POST /api/admin/users/{id}/ban` accepts `{reason, expectedVersion}`; unban accepts `{expectedVersion}`.
A changed state, audit entry and pending synchronization version are persisted together. Repeated
commands for the current state are idempotent. HTTP 200 confirms socket synchronization; HTTP 202
returns `synchronizationPending=true` after a delivery failure, with the account status already saved.
A durable scan retries pending versions every two seconds; old delivery versions cannot override
newer ones, and `lastBanVersion` carries revocation through a quick ban/unban pair.
Go verifies authoritative restrictions on reconnect, every new hold/purchase notification, and every
two seconds on open connections. It fails closed when verification or Redis is unavailable.
Checkout remains temporarily unavailable with `RESTRICTION_CHECK_UNAVAILABLE` while an unban is
still pending synchronization, preventing payment from racing with an old cleanup snapshot.
A network partition/Redis outage can delay physical cleanup; pending remains visible until confirmed.
The administrator can inspect status and the internal audit at `GET /api/admin/users/{id}/moderation`.
Reasons are never returned in `me`, socket messages, JWTs or customer errors.

Banned accounts can still log in and read their own existing orders/tickets. New checkout and
organizer mutations are rejected with `ACCOUNT_BANNED`; historical orders, sold seats and published
events are not changed. Checkout and moderation serialize on the same user row lock. Ban is
indefinite until an explicit unban. This release adds no payment, refund or order-expiration flow.


Safe verification (no configured application database):

```sh
./mvnw -o -Djooq.codegen.skip=true '-Dtest=*Test,!AssistantDialogueSmokeTest,!ModerationCrossServiceTest' test
```

On JDKs that cannot attach Mockito dynamically, supply the locally installed Mockito core jar as
`-DargLine=-javaagent:/absolute/path/to/mockito-core.jar`. The optional cross-service smoke starts
only its own disposable PostgreSQL schema, Java gRPC/loopback control fixture and a Go
miniredis/HTTP/WebSocket fixture. Start the isolated PostgreSQL described in
[auction-data-models.md](docs/auction-data-models.md) before running it:

```sh
SEATLOCK_AUCTION_POSTGRES_TESTS=true SEATLOCK_CROSS_SERVICE_TEST=true \
SEATLOCK_SOCKET_PROJECT=/path/to/seatlock_sockets \
  ./mvnw -Djooq.codegen.skip=true -Dtest=ModerationCrossServiceTest test
```

It requires the sibling Go project's test dependencies to be downloaded and writable `GOCACHE` /
`GOMODCACHE` directories. It never uses the application datasource or the socket project's `.env`.
The ordinary Go verification is `go test -race ./...`; the cross-service test skips unless the Java
fixture supplies explicit test-only addresses. Production PostgreSQL/Redis integration remains a
separate staging check; no configured PostgreSQL or Redis is used by these tests.

Waiting List (iteration 3, stage 8): [API, delivery guarantees, deployment and isolated manual checks](docs/waiting-list.md).

### Admin Analytics (iteration 3, stage 9)

ADMIN-only `GET /api/admin/analytics?from=YYYY-MM-DD&to=YYYY-MM-DD` uses inclusive Europe/Prague dates. Exact decimal monetary totals, separate primary/resale/Buy Now subsets, current snapshots and explicit historical coverage. [Contract and metric definitions](docs/admin-analytics.md); [implementation, tests, local update and manual checks](docs/admin-analytics-report.md).

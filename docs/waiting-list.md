# Waiting List — stage 8

Java and Go branches: `feat/waiting-list`. No automatic reservations, priority ordering, or queue. All active subscribers (including a reservation owner) receive the existing universal `WAITING_LIST_TICKET_AVAILABLE` notification; availability never removes a subscription.

## API

- Public `GET /api/activities/{id}/waiting-list`: authoritative availability; anonymous response always has `status: NONE`, `subscribed: false`, `joinedAt: null`.
- Authenticated `POST /api/activities/{id}/waiting-list`: join/rejoin while sold out. Duplicate active join is idempotent. Noneligible join returns HTTP 409 / `WAITING_LIST_NOT_ELIGIBLE`.
- Authenticated `DELETE /api/activities/{id}/waiting-list`: leave idempotently.
- Authenticated `GET /api/waiting-list?page=0&size=20`: own current/historical subscriptions, `{items,totalElements,totalPages,page,size}`; size 1–100.

Every item/state has `activityId,activityName,date,startTime,endTime,status,subscribed,eligible,availableSeatCount,saleSeatCount,reason,purchaseLink,joinedAt`. Status: `NONE | ACTIVE | LEFT | EVENT_ENDED | EVENT_CANCELLED`. Reason: null, `TICKETS_AVAILABLE`, `SALES_NOT_OPEN`, `EVENT_ENDED`, `EVENT_CANCELLED`. Joined time is ISO UTC. Responses use `Cache-Control: private, no-store` and derive ownership from the authenticated principal, never a request user ID.

Pool = distinct current offer seat IDs UNION seats with real SOLD tickets for that activity. Zero offers without sales is `SALES_NOT_OPEN`, never sold out. Available = current unsold offered seats without a live Go Redis reservation, plus active unexpired secondary auctions. Cached Redis `purchased` values do not determine SQL sales. Public availability for all sold primary seats can be answered from SQL without Redis; joining still requires the atomic Go snapshot/cursor to establish event ordering. When live holds are required and Go is unavailable, return HTTP 503 / `AVAILABILITY_UNAVAILABLE` with no invented availability. Unsubscription commits even if its refreshed response cannot be read from Go: a retry is safe.

The event ends at `(date + end_time) AT TIME ZONE 'Europe/Prague'` using PostgreSQL's real clock. Cancellation/date/end-time edits trigger deactivation immediately when appropriate. Reads and deliveries recheck lifecycle; a scheduled sweep deactivates entries as wall time passes. Rejoining a completed/cancelled event is forbidden. If an event is genuinely reopened/rescheduled into the future, explicit rejoin is allowed under normal sold-out rules.

## Sources and delivery

1. Go cancellation emits only after a successful owner-checked Lua release; repeated or foreign cancellation emits nothing.
2. Go TTL expiry uses durable `seatlock:hold_deadlines` and `seatlock:hold_metadata`. The sweeper can recover expired holds after Go downtime. Existing Redis expiration pubsub remains for the seat-map UI, not for reliable inbox delivery. New hold after an elapsed hold flushes the old generation first; the new hold is independent.
3. Existing `ActivityService.updateActivity` and `setOffers` compare offered seat IDs before/after their transaction. Newly saleable seats notify all subscribers once per successful transaction. Price changes and deleting/recreating the same seat mapping do not notify. With no active subscribers no extra Go dependency is introduced. If a necessary live snapshot fails, the edit rolls back, so no event is silently dropped.
4. Successful `AuctionService.create` writes the notification in the auction transaction, keyed by auction ID. Command replay creates no second notification. Seller is excluded; link is `/auctions/{id}`.

Go atomically writes release events into Redis Stream `seatlock:availability`. Java polls authenticated internal HTTP, locks the SQL activity, checks SQL sale/offer state and the current live hold, stores a unique `waiting_list_delivery` receipt, and writes all recipient inbox rows in one SQL transaction. It acknowledges (`XDEL`) only after commit. SQL or Go failures leave the event available for retry. Multiple instances/restarts/repeated ACKs cannot duplicate recipients because receipts and existing `(user_id,dedupe_key)` uniqueness persist. Receipts are intentionally retained to make arbitrary replay safe.

Recipients are active at processing time and their saved Redis stream cursor precedes the release event ID; leaving or finishing the event before delayed processing suppresses delivery. Cancellation and expiry reach all active subscribers, including the former hold owner if subscribed. The only own-source exclusion is the seller's own new auction. Purchased or newly reserved seats suppress stale release notifications. Subscriptions remain active after any availability notification. Links to primary purchase are `/event/{id}/seatmap`. The existing private notification SSE carries revision changes; inbox history is authoritative after reconnect.

Join, offer changes, checkout, event edits/deletion and availability deliveries coordinate through the activity row lock. Go atomically reads the live reserved seats and the stream last-generated ID. Join stores that cursor with membership; a release during snapshot→commit has a later cursor, waits for the activity lock and sees the committed subscriber. A delayed pre-join release is excluded by cursor order even after ACK or a same-millisecond transition. Membership ordering does not depend on clock synchronization. An availability response is a current snapshot and does not guarantee a later purchase.

## Configuration and upgrade

Java uses existing `SOCKET_INTERNAL_URL` and `SEATLOCK_INTERNAL_TOKEN`; Go requires the same internal token. Internal availability routes under `/internal/waiting-list` reject missing/wrong tokens and never expose reservation owners to browsers. Poll interval defaults to `seatlock.waiting-list.poll-ms=1000`.

Liquibase `06-waiting-list.xml` creates subscriptions (PK user+activity, active/event and own-history indexes), immutable processing receipts, and lifecycle trigger. Rollback removes only this module. Previous notifications remain intact. No jOOQ regeneration or working database access is needed.

Go compose enables Redis AOF with `appendfsync always` on the existing persistent volume for hold/outbox persistence. Apply at deployment; development did not restart or change the user's running Redis. Deploy Go before Java: Go adopts all still-live legacy reservations on startup without extending TTL. Reservations already expired before this upgrade have no recoverable history. Redis volume deletion/flush and disk loss are outside the delivery guarantee; a normal Java/Go/Redis restart with durable storage preserves pending events. Pre-upgrade holds expiring during the brief startup adoption scan may be unrecoverable because no durable metadata existed yet.

## Manual checks

Use disposable users/events only. Open the real seat map and finish or reserve every offered seat. Join as at least two other users; repeat the join and confirm one subscription each. Open `/waiting-list` and check its event link and status.

- Release the original owner's hold: each active subscriber receives one inbox entry and SSE revision; repeat release and confirm no duplicate. The subscriber remains ACTIVE.
- Hold again and let TTL expire. Stop only an isolated Go consumer during expiry, restart, and confirm one recovered entry. Restart Java after SQL commit but before ACK and confirm no duplicate.
- Hold again and successfully checkout before Redis release/expiry is processed. Confirm no release notification. Rehold by another user before delivery and confirm suppression.
- Leave one subscriber before processing a pending event; only remaining subscribers receive it. Join another user after the transition and confirm no historical alert.
- Add previously unoffered seats via setOffers (or existing event price-zone editing where allowed): one alert per active subscriber. Reprice the same offered seats and confirm no alert. Create an auction: all active subscribers except the seller receive the concrete auction link.
- Cancel or set the disposable event end time in Prague to the past. Subscriptions become inactive, no pending event delivers, join is rejected. Verify another account cannot see the first account's list or unread inbox.

## Isolated verification

Java safe suite: `SEATLOCK_AUCTION_POSTGRES_TESTS=true mvn -q -Djooq.codegen.skip=true '-Dtest=*Test,!SeatlockApplicationTests' test` using only fixture PostgreSQL `127.0.0.1:55439/auction_models_test`, a fresh schema per test. Do not run `SeatlockApplicationTests` against the user's environment.

Go: `GOCACHE=/private/tmp/seatlock-waiting-go-cache go test -race ./...`. Optional real Redis test explicitly accepts only disposable `127.0.0.1:56389`: `WAITING_REDIS_TEST_ADDR=127.0.0.1:56389 go test ./internal/redis -count=1 -v`.

`WaitingListBrowserFixture` is an explicit test-only standalone launcher on Java HTTP 18089, random Java gRPC/Go HTTP ports, disposable PostgreSQL schema and Redis 56389. It writes temporary fixture JWT credentials to `/private/tmp/seatlock-waiting-browser-credentials.json` without logging them. Its opt-in Go fixture serves actual internal endpoints and reservation service; browser tests use the frontend's separate fixture proxy for event GraphQL and these real REST/SSE routes. Smoke-only actions exist solely in the test profile; no production API gains these actions.

# Stage 8 server report

## Branches and working tree

- Java: stage work shared the same uncommitted working tree as the preceding stages.
- Go: `feat/waiting-list` contains the cumulative moderation, transport and waiting-list changes.
- Stage verification used isolated data. Publication records the cumulative implementation; branch labels do not imply separate stage commits.

## Implementation

`WaitingListController`, `WaitingListService`, DTOs and Liquibase `06-waiting-list.xml` / `waiting-list.sql` implement public truthful status, own-list privacy, join/rejoin/leave idempotency, PK uniqueness, lifecycle status and indexes. Lifecycle uses PostgreSQL clock and Europe/Prague event end time. The activity lock coordinates subscription changes with checkout, offers, event editing and delivery.

Cancellation, expiry and added seats notify every active subscriber, including the reservation owner when subscribed. Only a seller is excluded from their own new-auction event.

`WaitingListChanges`, `WaitingListJob`, `SocketAvailabilityClient` connect actual cancellation, expiry, added sale seats and new auctions to the universal Notification publisher. The old WaitingListNotifications writer remains compatible with its prior test and now uses the real seatmap route. ActivityService compares pre/post seat sets; AuctionService emits within its existing transaction and excludes seller. Checkout now acquires the activity lock. Legacy setOffers input uses BigDecimal in Java; existing Float GraphQL remains compatible and regression-tested.

Go `internal/redis/availability.go`, updates to restriction/reservation Lua and purchase cleanup implement durable hold deadlines/metadata, atomic release+outbox, adoption of live old holds, periodic expiry recovery and a snapshot containing both live holds and stream cursor. `internal/handler/availability.go` provides only service-token-authenticated snapshots/event batches/ACKs. Redis AOF/fsync settings are prepared in compose; they were not applied to the user's running Redis.

The snapshot cursor is stored with membership and compared numerically with the release's Redis Stream ID. Thus a pre-join or same-millisecond delayed event cannot notify a new subscription, and a release between snapshot and SQL commit cannot be lost to that subscription. No synchronization of Redis/Java clocks is needed for membership ordering. Receipt insert and notification fanout commit together; ACK follows commit. A transient failure leaves the valid event pending. A malformed legacy UUID record is diagnosed with a payload-free warning and acknowledged separately so it cannot block later valid records.

## Verification

- Final safe Java suite: **387 tests; 385 passed, 2 opt-in skipped; 0 failures, 0 errors**. Command: `SEATLOCK_AUCTION_POSTGRES_TESTS=true mvn -q -Djooq.codegen.skip=true '-Dtest=*Test,!SeatlockApplicationTests' test`.
- After the final clarification that reservation owners also receive cancellation/expiry alerts, all thirteen stage-8 Java tests were rerun successfully.
- Thirteen stage-8 Java tests: 9 PostgreSQL business/concurrency tests, 2 HTTP authentication/privacy tests, 1 real internal HTTP malformed-before-valid batch test, 1 failure/retry/ACK test. The complete historical suite also exercises migration rollback/reapply, GraphQL pricing/checkout/auction, notifications, moderation and access rules.
- Go final `go test -race ./...` passed, including six new outbox/snapshot tests. The real Redis expiry test passed against the disposable Redis 56389 **DB1**, separate from browser fixture DB0. Miniredis tests exercise cancellation races, replay/ACK/restart, TTL recovery, purchase suppression, rehold, adoption and stream cursor after ACK.
- Additional real AOF check passed: a pending expiry event created by the actual Go Lua was byte-for-byte identical (same Redis Stream ID and fields) after restarting only a new disposable Redis with `appendonly yes` / `appendfsync always`.
- Java compile is part of the passing test build. `git diff --check` passes in both projects.
- PostgreSQL tests used a newly created disposable PostgreSQL16 on 55439 and one temporary schema per test, never the configured application database55434. Redis used a new disposable Redis7 on56389, never the user's Redis6379.
- Real browser integration uses `WaitingListBrowserFixture` on18089, actual Java gRPC→Go reservation service, actual disposable Redis, SQL notification and existing Notification SSE, with the client's separate3108/18088 fixture proxy supplying event GraphQL/UI authentication mirror only. Final browser run passed: actual join/list/leave, cancellation and expiry → SQL Notification → SSE → UI update without reload, plus purchase/new-auction notification and its concrete detail route. Desktop/mobile had no runtime/overflow errors. Event GraphQL/me and visual seat websocket were supplied by the UI fixture, not a fully booted application stack.

## Deployment and boundaries

Deploy the Go bridge and complete adoption before enabling Java waiting-list subscriptions. Legacy holds still alive are adopted without changing TTL. Expiry before bridge adoption has no durable past metadata; because Go must precede the first waiting subscriptions, it cannot represent a missed stage-8 subscriber notification. The bridge survives normal process/container restarts with the configured persistent AOF storage. Redis volume deletion/flush and disk loss remain outside its guarantee.

The public response is a current snapshot, not a reservation. Availability can be consumed before a user follows a notification; a purchase still validates the real sale state. There is no queue or automatic reservation. Delayed releases are suppressed if the seat was bought/reheld, the subscriber left, or the event ended/cancelled. Full API and manual scenarios are in [waiting-list.md](waiting-list.md).

The frontend also links subscriptions to `/auctions?activityId={UUID}` using the existing exact backend filter, preventing ambiguity between identically named events. Availability includes secondary auctions: SOLD auction tickets cannot be counted as primary available, and the existing unfinished-ticket unique index prevents two active auctions for one ticket.

All own test Java/Go processes and disposable PostgreSQL/Redis containers were stopped/removed after verification. Temporary fixture JWT credentials were deleted. The user’s running stack was untouched.

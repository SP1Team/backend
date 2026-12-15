# Auction backend (iteration 3, stage 3)

> Stage 5 local Pay, Buy Now reservations, ownership history and restrictions supersede the earlier payment placeholders below. See [auction-payments.md](auction-payments.md).

This stage implements manual ticket resale auctions and their one-hour payment reservation.
It does not charge/deposit money, transfer a sold ticket to a winning bidder, implement automatic
bidding, start Buy Now checkout, notify users, or change the assistant. The ticket stays with its
original owner throughout ACTIVE and AWAITING_PAYMENT. A bid is binding and cannot be retracted.

## Purchase history and exact money

`ticket.purchase_price NUMERIC` is a nullable, immutable snapshot. The existing paid checkout now
reads NUMERIC offer prices into BigDecimal, sums with BigDecimal, and inserts each ticket with
its own agreed offer price in the same transaction. Later offer edits cannot change the snapshot.
Only `offer.price` and `app_order.total_price` are converted from DOUBLE PRECISION to NUMERIC;
PostgreSQL uses `::text::numeric` to preserve each existing float's shortest round-trip decimal
representation. The application cannot reconstruct more precision than the old float retained.
Existing public GraphQL Float fields and numeric REST order/seat-map response shapes remain
compatible; conversion to Double occurs only at these legacy output/input boundaries, never
in checkout calculations or auction calculations. New auction JSON amounts are exact plain decimal strings backed by BigDecimal; see `auction-frontend-integration.md`.

Old tickets are deliberately not backfilled. There is no payment receipt/immutable paid-price
ledger in the current repository. Even a single-ticket order contains only a mutable total;
neither that total nor today's editable offer is reliable history. Listing a legacy ticket without
a snapshot returns 409 `ORIGINAL_PRICE_UNAVAILABLE`. No average or guessed purchase price is used.
The DB trigger disallows changing a purchase snapshot, including NULL, after insertion; a future
verified-history recovery workflow needs its own audited migration/authorization.

All ratios use exact multiplication of the ticket snapshot, without float arithmetic or a new
rounding policy. For 500 Kč: start 450, step 5, maximum bid 750, Buy Now 875, Buy Now seller payout
750, platform commission 125. The latter two always sum to Buy Now. Fractions below a haler can
result for small/high-precision purchase prices; they remain exact NUMERIC/BigDecimal until a
later payment stage defines currency settlement rounding. Free tickets cannot be auctioned because
the required one-percent step would be zero. There are no normal-auction fees added in this stage.

## Rules, clock and durable completion

Creation locks/rechecks the current user, ticket, owning paid order and event. It requires the
actual owner, SOLD ticket, PAID order, positive known purchase snapshot, no unfinished auction,
and a noncancelled event. The current TicketStatus enum contains only AVAILABLE and SOLD; any
other stored status (including USED) is rejected. There is no check-in API. A future check-in
must use the ticket lock/guard described in `auction-data-models.md`. `activity.cancelled_at`
is the new nullable cancellation signal; this stage adds no event cancellation API.

The caller chooses whole `durationSeconds`, 1..86400. End is inclusive at
`min(now + 24 hours, eventStart - 4 hours)`, and eventStart must be strictly more than 4 hours away.
With 48/28/20/12/6/4 hours remaining, the limits are 24/24/16/8/2/no listing.

The existing event date/start_time is interpreted in Europe/Prague. Auction TIMESTAMP columns
hold UTC values, and all auction API instants contain the Z offset. The PostgreSQL wall clock
`timezone('UTC', clock_timestamp())` is read after locks, rather than the timestamp from transaction
start. Thus a bidder blocked past endsAt cannot win using an old transaction timestamp. Four-hour
safety windows, the 24-hour duration and the one-hour payment deadline are elapsed UTC durations,
including Prague daylight-saving transitions. The legacy event model cannot distinguish the two
occurrences of an ambiguous autumn wall time; Java ZoneId selects the earlier offset, and shifts
a nonexistent spring wall time forward. Event timezone/offset authoring is a separate concern.

The first bid must be >= startingPrice; each later bid >= currentPrice + minimumIncrement;
all bids <= maximumPrice. A seller cannot bid. The exact maximum immediately records the bidder
as winner, sets AWAITING_PAYMENT, completedAt to that bid's time, and paymentDeadline to +1 hour.
Normal elapsed auctions record completedAt = endsAt and deadline = endsAt + 1 hour, irrespective
of worker delay. Auctions without bids become EXPIRED. At now >= paymentDeadline, the state
becomes PAYMENT_EXPIRED, releases the ticket, retains all bids/winner/deadline, and makes no offer
to the next bidder. Ownership has not moved, so the owner can list again. No sanctions are added.
The seller can cancel only ACTIVE auctions without any bid; BUY_NOW_PENDING cannot be cancelled.

`AuctionClosingJob` polls persisted due ACTIVE/AWAITING_PAYMENT rows every second (configurable
`seatlock.auctions.close-delay-ms`), up to 200 rows per pass. Each row has its own transaction and
FOR UPDATE SKIP LOCKED; several processes can work together. A restart needs no in-memory timers
or Redis. If both auction end and payment hour elapsed during downtime, one processing pass goes
straight to PAYMENT_EXPIRED. COMPLETED and BUY_NOW_PENDING are never expired by this worker.
GET by ID also settles its row transactionally. List status/filter projections enforce the clock
even before a worker has persisted a transition; they do not take a lock on every catalog row.

Mutations lock the current user (serializing moderation/idempotency), then auction or ticket as
applicable. The previous stage's PostgreSQL ticket/order triggers and partial unique unfinished
index remain authoritative for inventory protection. Auction row locks serialize bids, cancellation
and completion. Successful create/bid/cancel requests require a UUID `Idempotency-Key`, retained
in `auction_command` by actor+key with operation and SHA-256 payload fingerprint. Same payload
returns the same auction/bid identity, including after process restart; amounts compare canonically
(e.g. 450 and 450.00). Reusing a key for another operation/payload returns 409 IDEMPOTENCY_CONFLICT.
Create/cancel replays return the resource's current state, not a byte-for-byte original response.
Failed commands do not consume their key. A late conflicting bid still commits an already-due
completion; business conflicts do not roll back that valid clock transition.

BANNED users cannot create, bid or cancel. An incomplete restriction synchronization fails closed
with 503 RESTRICTION_CHECK_UNAVAILABLE. Reads/login remain available. No email, ban reason, raw
participant UUID, automatic maximum or payment data is returned in auction/bid DTOs. Only own
seller/leading/winner/own-bid booleans identify the authenticated viewer's relationship.

## REST API

Like the existing public GraphQL event catalog, GET catalog, detail and anonymized history are
public. JWT bearer or existing accessToken cookie is required for mutations and personal lists.
The existing CORS origin policy permits Idempotency-Key. No actor/seller ID is accepted in a body.

| Method | Path | Purpose |
| --- | --- | --- |
| POST | /api/auctions | `{ "ticketId": "uuid", "durationSeconds": 3600 }`, returns 201 |
| GET | /api/auctions/{id} | Detail with serverTime and UTC lifecycle instants |
| GET | /api/auctions | Catalog; all statuses unless status filter supplied |
| GET | /api/auctions/mine | Auctions sold by authenticated user |
| GET | /api/auctions/participating | Auctions with any bid by authenticated user |
| POST | /api/auctions/{id}/cancel | Owner cancellation; Idempotency-Key required |
| POST | /api/auctions/{id}/bids | `{ "amount": 450.25 }`, returns 201; Idempotency-Key required |
| GET | /api/auctions/{id}/bids | Oldest-first paginated binding bid history |

List filters: status (AuctionStatus), activityId, q (case-insensitive substring in event name,
searched on the server across all matching rows), sort = endsAt / createdAt / priceAsc / priceDesc,
page (zero-based), size (1..100, default 20). Sorts have a UUID tie-breaker. History accepts page/size.
Pages use `{items,total,page,size}`. Invalid enums/UUID/body/key return 400, unauthenticated personal
requests 401, ban 403, missing resources/nonowned ticket cancellation 404, rule conflicts 409.
Notable conflict codes: TICKET_NOT_ELIGIBLE, TICKET_ON_AUCTION, ORIGINAL_PRICE_UNAVAILABLE,
EVENT_CANCELLED, EVENT_TOO_CLOSE, SELF_BID_FORBIDDEN, BID_OUT_OF_RANGE, AUCTION_CLOSED,
CANCELLATION_FORBIDDEN, IDEMPOTENCY_CONFLICT. Client-supplied price/seller fields have no effect.

```sh
# Use an existing valid access token and a newly purchased paid ticket.
curl -X POST http://localhost:8080/api/auctions \
  -H "Authorization: Bearer $ACCESS_TOKEN" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $(uuidgen)" \
  -d '{"ticketId":"YOUR-PAID-TICKET-UUID","durationSeconds":3600}'

curl 'http://localhost:8080/api/auctions?status=ACTIVE&q=Jazz&sort=endsAt&page=0&size=20'

curl -X POST http://localhost:8080/api/auctions/YOUR-AUCTION-UUID/bids \
  -H "Authorization: Bearer $BIDDER_ACCESS_TOKEN" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $(uuidgen)" -d '{"amount":450}'
```

Stage 5 replaces the former internal payment placeholder with the local Pay command, atomic ticket transfer and persisted receipt; see [auction-payments.md](auction-payments.md).

## Reproducible verification

Use only an expendable PostgreSQL 16 instance on the fixed port below. Tests never read .env or
application datasource settings; each test creates/drops its own random schema. Never run schema
or code generation against an unspecified application database.

```sh
docker run --name seatlock-auction-models-test --detach --rm \
  -e POSTGRES_DB=auction_models_test -e POSTGRES_USER=auction_test \
  -e POSTGRES_PASSWORD=auction_test_only -p 127.0.0.1:55439:5432 postgres:16-alpine
docker exec seatlock-auction-models-test pg_isready -U auction_test -d auction_models_test

SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -Djooq.codegen.skip=true \
  -Dtest=AuctionTimingTest,AuctionBackendPostgresTest,AuctionHttpTest,AuctionModelsPostgresTest test

SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -Djooq.codegen.skip=true \
  '-Dtest=*Test,!AssistantDialogueSmokeTest,!ModerationCrossServiceTest' test

# Same package/codegen settings as Dockerfile, without requiring application services.
./mvnw -o clean package -DskipTests -Djooq.codegen.skip=true

docker stop seatlock-auction-models-test
```

The PostgreSQL classes are opt-in via SEATLOCK_AUCTION_POSTGRES_TESTS=true. H2 tests do not establish
production locking behavior. Live assistant smoke tests, Go cross-service fixture and the separate
full SeatlockApplicationTests startup require their own external services and are not included.
No running user service/database is migrated or reconfigured by these checks. Existing Dockerfile,
compose configuration, credentials and frontend are unchanged by this stage.

Coverage includes exact example ratios; immutable/new and missing/legacy history; fractional old
float migration, rollback/reapply; owner/paid/SOLD/cancelled/banned/sync checks; exact duration and
DST boundaries; first/min/max bids; no self-bidding or cancellation after a bid; one-hour deadline
including delayed worker and restart; privacy and public/personal HTTP/JWT/CORS access; real
PostgreSQL simultaneous bids, first bid versus cancel, duplicate commands, competing workers and
bid blocked beyond deadline. A real Spring-wired multi-ticket checkout with 500 and 123.45 prices
verifies total 623.45, edits both offers, lists from original snapshots, bids to maximum, waits for
payment, expires payment and relists with the unchanged owner. No payment or notification is faked.

Verification on 2026-12-12: focused auction suite 40/40 passed (27 PostgreSQL, 8 exact timing/DST,
5 HTTP/security); complete isolated regression 272/272 passed, zero failures/errors/skips.
`./mvnw clean package -DskipTests -Djooq.codegen.skip=true` passed and produced the executable
Spring Boot JAR. `git diff --check` passed. No Docker image was rebuilt or deployed. An interrupted
run during a host/OrbStack pause produced connection timeouts; the complete suite above was rerun
successfully after the test PostgreSQL's readiness was confirmed.

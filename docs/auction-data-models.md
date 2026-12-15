# Auction data models (iteration 3, stage 2)

This stage adds internal persistence models only. There are no auction HTTP/GraphQL operations,
jobs, payment processing, bidding algorithms, notifications or assistant changes. Existing public
ticket/order responses and their statuses are unchanged. The client needs no new contract yet.

Apply the normal Liquibase master changelog. `v4.0/02-auction-data-models.xml` adds `auction`,
`auction_bid` and `auto_bid`; its second changeset installs PostgreSQL constraints/triggers from
`auction-ticket-guards.sql`. Prior migrations, including stage 1 user moderation, remain included.
No existing ticket, order, owner or price is rewritten by this migration.

The domain classes and generated jOOQ tables/records use `BigDecimal`/PostgreSQL `NUMERIC` for
all new monetary values. There is no floating point conversion and no currency/decimal-scale
policy imposed in this preparation stage. Non-finite PostgreSQL numeric values are rejected.
Legacy primary-sale `Offer`/`Order` monetary types remain as before; they are not used to calculate
auction bids. Future listing creation must snapshot the actual original purchase price rather
than treat a potentially edited offer as purchase history.

`Auction` stores the ticket, historical seller, original/starting/current/maximum prices, minimum
increment, optional buy-now price, creation/end times, leader, winner, status, payment deadline and
actual completion time. `maximumPrice` is an optional ceiling and, when supplied, cannot be lower
than the current price. `buyNowPrice` is optional. This stage does not choose pricing ratios,
maximum durations, bid tie-breaking, payment windows, or status transition rules. Timestamps follow
the existing application's `LocalDateTime`/`TIMESTAMP` convention.

`AuctionBid` stores user, amount, placement time and `MANUAL`/`AUTOMATIC` type. Its rows are
append-only. Auction identity, ticket and seller cannot be reassigned, and auctions cannot be
deleted. Foreign keys have no cascading deletes; account/ticket deletion cannot remove bid
history. The existing admin deletion handler returns its existing related-data conflict for
participants with history.

`AutoBid` stores one configuration per auction/user, a private maximum, `ACTIVE`/`INACTIVE` status
and creation/update times. These two statuses express only whether the setting is enabled;
additional lifecycle statuses can be added when their behavior is defined. The maximum is
`@JsonIgnore` and its repository suppresses jOOQ bind-value/result logging. No public participant
DTO or resolver exposes the setting. Future owner-only editing needs explicit authentication and
an owner-only response DTO; do not expose generated records or log database error details containing
private values.

## Ticket and ownership protection

The current owner continues to be derived from `ticket.order_id -> app_order.user_id`; no second
owner field can get out of sync. The auction's seller is a historical snapshot, not an ownership
transfer. `ACTIVE`, `AWAITING_PAYMENT` and `BUY_NOW_PENDING` lock the ticket, including the payment
period. Setting a leader/winner leaves ownership with the seller.

A partial unique index allows at most one unfinished auction per ticket, including concurrent
inserts or transitions. PostgreSQL row locks serialize auction writes with ticket changes and
changes to its paid order. Listing requires the seller to own a `SOLD` ticket in a `PAID` order.
On first entering a locking state, unchanged writes to the ticket/order also create MVCC versions:
an older `REPEATABLE READ` snapshot must abort rather than bypass a newly created auction. These
writes change no business fields; neither legacy table has an update timestamp or an unrelated
update trigger. Adding such a trigger later must account for this deliberate concurrency fence.
While locked, the ticket's status, order, seat and offer cannot change, it cannot be deleted, and
the owning order's user/status cannot change. Tickets remain `SOLD`, so current seat maps, gRPC
purchased-seat reads and checkout continue to treat them as unavailable.

There is currently no ticket use/check-in API or transfer API. A future use handler must lock the
ticket and check for an unfinished auction in its transaction before admitting a person, then
persist use through the protected ticket state. The DB guard rejects a racing ticket status change,
but cannot undo an external admission side effect performed before that transaction succeeds.
A future handler that uses a separate check-in table must join the same locking protocol and
enforce the auction guard; merely recording a row elsewhere does not invoke the ticket trigger.

The payment workflow is a later stage. It must verify successful payment and atomically finalize
the auction and transfer the ticket, with the appropriate locks. Stage 2 does not interpret a
database status update as evidence of external payment. Terminal auction states release the lock,
retain history, and allow another auction for that ticket if it is still owned/paid/sold.

## Verification

Production concurrency invariants are PostgreSQL-specific. Existing H2 regression tests still
apply the portable tables/checks; they are not evidence for PostgreSQL triggers or locks.

`AuctionModelsPostgresTest` is deliberately opt-in and never uses the application's datasource or
`.env`. It requires an expendable PostgreSQL 16 database at the fixed test address below. Every
test creates a random `auction_test_*` schema, applies the full Liquibase history and drops only
that schema afterward. It tests rollback/reapply on existing data, exact prices, generated
metadata, constraints, history, privacy, checkout/admin compatibility, transaction rollback and
concurrent auction creation versus ownership changes, transfer, use and deletion in both orders,
including older `REPEATABLE READ` snapshots and different tickets sharing one order.

```sh
docker run --name seatlock-auction-models-test --detach --rm \
  -e POSTGRES_DB=auction_models_test -e POSTGRES_USER=auction_test \
  -e POSTGRES_PASSWORD=auction_test_only -p 127.0.0.1:55439:5432 postgres:16-alpine

# Wait for pg_isready in this test container before running Maven.
docker exec seatlock-auction-models-test pg_isready -U auction_test -d auction_models_test

SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -Djooq.codegen.skip=true \
  -Dtest=AuctionModelsPostgresTest test

# Full offline regression suite (live assistant and Go cross-service fixtures are separate).
SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -Djooq.codegen.skip=true \
  '-Dtest=*Test,!AssistantDialogueSmokeTest,!ModerationCrossServiceTest' test

docker stop seatlock-auction-models-test
```

Without `SEATLOCK_AUCTION_POSTGRES_TESTS=true`, the PostgreSQL class is skipped. Offline commands
require dependencies to be cached. `SeatlockApplicationTests` is a separate full application
startup check that requires configured external services and is outside this isolated suite.
To regenerate jOOQ, first migrate the expendable test database, then explicitly pass
`-Ddatabase_url=jdbc:postgresql://127.0.0.1:55439/auction_models_test`,
`-Ddatabase_username=auction_test` and `-Ddatabase_password=auction_test_only` to the migration and
generation commands. Never use an unspecified application database for this verification.

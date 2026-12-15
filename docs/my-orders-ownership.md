# My Orders ownership and history

Order classification is decided on the server and is shared by `getOrders`, `getUpcomingOrders`,
`getPastOrders` and `getOrderById`. Existing order payment status, original total/creation time,
activity and seat history remain intact. No migrations or application-data edits are required.

```graphql
fragment OrderOwnership on Order {
  historySection
  totalTicketCount
  ownedTicketCount
  transferredTicketCount
}
```

All four fields are non-null. `historySection` is `OrderHistorySection`:

- `UPCOMING`: this order still currently owns at least one ticket whose event date is today or
  later in Europe/Prague. Existing date-only order boundaries are retained.
- `PAST`: there is dated ticket history and no remaining upcoming ticket in this order.
  This includes future events when every ticket has already transferred to a resale order.
- `UNDATED`: there is no event-date information, or a remaining ticket has an unknown date
  and no known upcoming ticket. Empty orders are not treated as sold orders.

`totalTicketCount` counts distinct ticket membership from current ownership plus immutable
`order_ticket_history`. `ownedTicketCount` counts tickets whose current `ticket.order_id`
exactly equals this order ID. `transferredTicketCount` is the difference. Counts and section
come from the same SQL statement and snapshot as the list/detail data. Filtering does not
reduce these order-wide counts. Missing client/API data must remain unknown, rather than
becoming zero or an inferred completed sale.

An active auction, Buy Now reservation or auction awaiting payment leaves the ticket in the
seller's order. Only committed successful payment changes ownership. Every resale creates a
new buyer order, so a later resale or buyback by the original user never reactivates an older
order. `Ticket.transferred` remains the per-ticket historical marker. The profile uses the same
order list contract; `me` has no separate upcoming counter.

Targeted tests use disposable PostgreSQL 55439 schemas only, including real auction payments:
full and partial transfer, original payment/seat preservation, buyer visibility, active/pending
auction ownership, repeated resale and buyback, today/past dates, undated empty orders,
transaction rollback/uncommitted visibility and filtered counts. GraphQL tests cover the fields
on lists and detail, while existing access tests retain owner scoping.

Verification on 2026-12-15: full offline `SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -q
-Djooq.codegen.skip=true package` passed 420 tests (418 passed, two opt-in skipped; zero
failures/errors), including isolated application-context startup. Standard Dockerfile build passed.

Deploy using the standard API image and preserve the instance's existing runtime configuration.
The change requires no data backfill. Verify the non-null ownership fields through GraphQL
introspection and compare existing order data after deployment.

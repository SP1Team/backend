# Seat prices when creating an event

The existing `createActivity` GraphQL mutation creates the event, offers and their seat assignments
in one transaction. This stage connects the new form to that path and adds an exact decimal input,
explicit intent to open sales, exact display/read fields and validation. There are no migrations,
new payment tariffs, quote endpoint, offer editor changes or user/demo data migrations.

## Hall inventory and price groups

```graphql
query HallSeats($id: ID!) {
  getHallSeatMap(id: $id) {
    rows { number seats { id rowNumber seatNumber } }
  }
}
```

This existing read returns actual seat UUIDs for the selected hall. Whole-hall, row and individual
seat choices are UI groupings: `createActivity` receives the concrete UUIDs, never trusts client row
numbers and checks every seat against the selected hall. Changing the hall requires reloading its
inventory and discarding old assignments. Repeated seat UUIDs within/across groups are rejected.
There is no requirement to price every seat: unassigned seats stay unavailable for purchase.

Allowed types are VIP, STANDARD and ECONOMY. Several disjoint groups can use the same type with
different prices. The seat map returns the actual price for each seat; `priceZones` can therefore
contain repeated type names with different prices. Clients must not use type alone as a group key.

## Compatible mutation contract

```graphql
mutation CreatePricedEvent($input: ActivityInput!) {
  createActivity(input: $input)
}
```

Example variables (placeholder UUIDs, not an instruction to create records automatically):

```json
{
  "input": {
    "name": "Your event",
    "date": "2027-01-20",
    "startTime": "18:00",
    "endTime": "20:00",
    "hallId": "HALL-UUID",
    "categoryId": "CATEGORY-UUID",
    "performer": [],
    "requireSeatPricing": true,
    "priceZones": [
      {"ticketType": "STANDARD", "priceExact": "500", "seatIds": ["SEAT-A-UUID"]},
      {"ticketType": "STANDARD", "priceExact": "123.4567890123456789", "seatIds": ["SEAT-B-UUID"]}
    ]
  }
}
```

`PriceZoneInput` retains `ticketType`, `seatIds` and legacy `price: Float`, and adds
`priceExact: String`. The old Float field is now optional so a new client can send only priceExact.
Existing callers that send only numeric price continue to work. A price must exist through one of
the two fields. If both are present they must describe the same decimal value; a conflicting legacy
approximation is rejected, so new clients should omit price entirely.

The new string path goes straight to BigDecimal and PostgreSQL NUMERIC without passing through
Double. Accepted syntax is ASCII digits with an optional dot and fractional digits, e.g. `0.0001`;
no exponent, sign, comma, surrounding whitespace, NaN or Infinity. Values must be strictly positive;
zero was already disallowed by the previous input validation. There is no two-decimal rounding or
new business precision cap. Input is checked against PostgreSQL unconstrained NUMERIC's technical
limits (131072 integer digits and 16383 fractional digits) before persistence.

`requireSeatPricing: true` rejects empty priceZones. A form opening sales sends true, with at least
one nonempty price group. Missing/false preserves the old empty-list behavior, which creates a
public event **without ticket sales**. There is no hidden/draft event status. Any form exposing that
option must label it honestly and require explicit confirmation. Nonempty groups must always
contain at least one valid seat, irrespective of this flag.

## Validation, authorization and atomicity

The existing ADMIN > ORGANIZATION role hierarchy permits admins/organizers to create events;
customers and guests are rejected. Current account moderation is checked, including banned
accounts with an older principal. All groups, prices, duplicates and seat ownership are validated
before inserting the event. Selected seat rows are locked FOR SHARE until the creation transaction
finishes, preventing a concurrent seat deletion/reassignment from bypassing the selected-hall check.

Any offer/seat-mapping failure rolls back the event and previously inserted offers/mappings.
The existing activity indexing listener runs after transaction commit. The form must check both
GraphQL errors and `createActivity === true` before announcing success or navigating away.

Pricing failures use GraphQL BAD_REQUEST with `extensions.code`:

| Code | Meaning |
| --- | --- |
| SEAT_PRICING_REQUIRED | Sales were requested but no groups were supplied |
| INVALID_PRICE | Missing, nonpositive, malformed/nonfinite or unsupported NUMERIC amount |
| PRICE_FIELDS_CONFLICT | price and priceExact disagree |
| INVALID_PRICE_ZONE | A group/ticket type is missing |
| EMPTY_PRICE_ZONE | A group has no seats |
| DUPLICATE_SEAT_PRICE | A seat occurs more than once |
| SEAT_NOT_IN_HALL | A selected seat is absent or belongs to another hall |

GraphQL schema/binding errors (invalid UUID/type/null required field) retain the existing request
validation handling. Authorization and ACCOUNT_BANNED behavior remain unchanged.

## Reading prices and confirmed totals

`getSeatMap` keeps legacy numeric fields and adds exact strings:

```graphql
query EventSeats($id: ID!) {
  getSeatMap(id: $id) {
    rows { number tickets { id seat row type price priceExact } }
    priceZones { type price priceExact }
  }
}
```

Unassigned seats have null price/priceExact. For priced seats and price groups, priceExact is derived
from the original BigDecimal with toPlainString, not from the legacy Double. Group priceExact is
nonnull. Legacy group price is now nullable for NUMERIC values outside finite Double range; ordinary
existing prices retain their previous numeric values. The client should prefer priceExact whenever
present. Currency follows the application's CZK/Kč convention without conversion.

Checkout still sums only the selected offer prices in BigDecimal and snapshots each paid ticket's
own price. No service/delivery fees are added. Existing `Order` queries (`getOrders`, periods and
`getOrderById`) gain `totalPriceExact: String`, taken from the persisted NUMERIC total. Legacy
`totalPrice: Float` remains. This supplies the authoritative confirmed total without a new quote API.
The precise checkout path must not invent a charge absent from that persisted total. Existing
legacy display behavior outside this path is unchanged by the backend.

The auction then derives ratios from the immutable paid ticket snapshot, including different
nominals within one order. Later event/offer edits do not reprice that snapshot.

## Verification and local runtime

```sh
SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -Djooq.codegen.skip=true \
  '-Dtest=*Test,!AssistantDialogueSmokeTest,!ModerationCrossServiceTest' test
```

The complete isolated backend suite passed 299 tests with zero failures/errors/skips. New coverage
includes 17 exact-price/legacy/format/NUMERIC boundary tests and four real GraphQL + Spring method
security + transaction + PostgreSQL scenarios. The latter cover one-request priced creation,
multiple different amounts of the same ticket type, exact seat maps, unavailable unassigned seats,
checkout snapshots, exact confirmed order reads and correct auction pricing. Rejection cases cover
guests/customers/bans, missing and actual foreign seats, duplicates within/across groups, empty
required pricing, bad/conflicting prices and legacy/draft compatibility. A test-only DB trigger
fails the second offer insert and confirms that no event/partial offers/mappings remain.

Only the expendable PostgreSQL at 127.0.0.1:55439 and random schemas receive test fixtures. No records,
accounts or purchases were created in the user's database. The Java image was rebuilt on the
existing private runtime configuration; PostgreSQL, Redis, Elasticsearch and sockets retain their
original volumes and environment. There are no new schema migrations for this stage.

Manual UI: http://localhost:3000/admin/activities/new. Local GraphQL: http://localhost:8080/graphql.
A user can create their own future event and prices in the form, buy a new ticket through the
normal seat map/cart/purchase flow, then list it at /auctions/new. The previous database still has
no future events and no paid tickets with reliable historical auction snapshots; it was not seeded.

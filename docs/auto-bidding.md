# Automatic bidding (iteration 3, stage 4)

> Stage 5 local Pay, Buy Now reservations, ownership history and restrictions supersede the earlier payment placeholders below. See [auction-payments.md](auction-payments.md).

The existing `auto_bid`, `auction_bid` and `auction_command` tables support this stage.
There is no schema change. Prices remain exact PostgreSQL NUMERIC and Java BigDecimal values.
The listing, expiry and payment rules in [auction-backend.md](auction-backend.md) continue to apply.

## Owner API

Use the existing JWT or accessToken cookie. The actor always comes from authentication.
All three operations return 200 and the current private setting. PUT and DELETE require a
UUID `Idempotency-Key`. A successful retry with the same actor, key and canonical amount returns
the current setting without changing priority or replaying a bid. Reusing the key for a
different payload or operation returns 409 `IDEMPOTENCY_CONFLICT`.

| Method | Path | Action |
| --- | --- | --- |
| GET | /api/auctions/{id}/auto-bid | Read the caller's setting |
| PUT | /api/auctions/{id}/auto-bid | Enable or increase with `{"maximumAmount":"650.00"}` |
| DELETE | /api/auctions/{id}/auto-bid | Turn off future bids and keep all binding bids |

```json
{
  "auctionId": "82f4afec-8529-45f2-823d-debc5cd74d00",
  "active": true,
  "maximumAmount": "650.00",
  "updatedAt": "2026-12-14T20:00:00Z"
}
```

A missing setting has `active=false`, `maximumAmount=null`, `updatedAt=null`.
Disabled and closed settings have `active=false` and `maximumAmount=null`. An enabled limit
that can no longer cover the next bid remains visible to its owner until disabled or closed.
The owner can raise it while the auction still accepts bids. An existing leader can enable
or raise a limit without changing an uncontested price. Disabling cannot retract a bid,
change the leader or reopen seller cancellation. Enabling again sets a new priority.

The accepted limit range is inclusive from `nextBidAmount` to `maximumPrice`.
A lower or unchanged enabled limit returns 409 `AUTO_BID_NOT_INCREASED`.
An out-of-range value returns 409 `AUTO_BID_OUT_OF_RANGE`. The usual 400 invalid request,
401 unauthenticated, 403 account ban, 503 pending restriction synchronization, 404 missing
auction and 409 `SELF_BID_FORBIDDEN` or `AUCTION_CLOSED` responses apply. Suspended accounts
can read their own settings. While restricted, they cannot change them or place automatic bids.

Public detail and catalog projections contain no private configuration. The history page
and manual POST response add `type` with `MANUAL` or `AUTOMATIC`. A successful manual command
returns the caller's binding manual bid, even when a simultaneous automatic response took
the lead. Refresh the detail, history and private setting after commands. Auction HTTP
responses use `Cache-Control: private, no-store`. The authenticated participating list also
includes users who set a limit and were immediately outbid before placing any binding bid.

## Resolution under the auction row lock

Each manual bid or limit change locks the auction first. Bidding locks the actor and possible
responders in stable user-ID order before reading the PostgreSQL wall clock. This serializes
moderation and idempotency across requests and prevents a waiting command from bidding after
the deadline. Competing commands on the same auction serialize across server instances.

1. An accepted manual bid enters the binding history at the supplied amount.
2. The first automatic bid can start at the starting price. Later automatic bids require a full
   increment above the latest binding bid. If the remaining allowance is too small, the manual
   bid stands, including an exact match with an automatic limit.
3. PostgreSQL ranks all active eligible bidders who can afford the next bid by limit descending
   and setting time ascending. Raising or re-enabling refreshes this timestamp. It is strictly
   ordered within the locked auction, including a repeated clock reading. Equal limits favor
   whoever set that amount first.
4. Only the two highest eligible limits can affect the price. A sole responder bids the next
   minimum. A sole eligible leader leaves the price unchanged. With two competitors, the price
   is the lesser of the highest limit and the second limit plus one increment. For equal
   limits the first participant wins at the shared amount. The minimum increment is measured
   from the previous binding bid. Private offers produce no intermediate history rows.
5. The transaction records at most one automatic bid, persists the final leader and price,
   and stores the command. An actual bid at the maximum immediately starts the one-hour
   payment period. Merely configuring the maximum does not. When less than an increment
   remains below the maximum, the existing auction waits for the scheduled close. Closing
   disables active settings. Database failures roll back every write in the command.

For a 500 Kč ticket with a 450 Kč start and a 5 Kč increment, A enables 650 Kč. Binding
history is A automatic 450, B manual 500, A automatic 505, B manual 550, A automatic 555,
B manual 660. B leads at 660 Kč.

## Verification

Start the expendable PostgreSQL 16 instance from [auction-backend.md](auction-backend.md)
on port 55439. Each PostgreSQL test creates and removes its own random schema.

```sh
SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -Djooq.codegen.skip=true \
  -Dtest=AutoBiddingPostgresTest,AuctionHttpTest test
SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -Djooq.codegen.skip=true \
  '-Dtest=*Test,!AssistantDialogueSmokeTest,!ModerationCrossServiceTest' test
```

The HTTP suite covers authentication, actor binding, idempotency keys, exact decimal strings,
cache policy and CORS. Transaction tests cover the worked example, ties, step boundaries,
several limits, cancellation, expiry, suspended accounts, privacy in JSON and SQL debug logs,
rollback, duplicate requests, and concurrent manual bids, automatic bids and deactivation.

Final isolated verification on 2026-12-14 passed 322 tests with zero failures, errors or skips,
including 21 automatic bidding PostgreSQL tests and 9 auction HTTP tests. The offline Maven
package build with jOOQ code generation disabled produced the Spring Boot JAR. The temporary
PostgreSQL container was stopped. No working database, running Seatlock service, live assistant
or Go cross-service fixture was used for this verification.

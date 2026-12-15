# Stage 5 — local auction checkout

Stage 5 records a local sale using the same payment convention as ordinary checkout. There is no payment provider, wallet, payment simulation, network request, webhook, money movement or confirmed seller disbursement. `sellerAmount` is the recorded sale allocation, not an actual payout. The assistant/chatbot is unchanged.

## Lifecycle and exact amounts

An ordinary win is payable for exactly one hour from the persisted win time (the scheduled end, or the instant the maximum bid is reached). `AWAITING_PAYMENT` locks the existing sold ticket. The server computes the price from the winning bid: buyer amount = seller amount, commission = 0. For a ticket originally purchased for 500 Kč, Buy Now records buyer amount 875, seller amount 750 and commission 125. All new monetary operations use `BigDecimal` and PostgreSQL `NUMERIC`; REST decimal amounts are strings. Original `ticket.purchase_price` remains immutable through every resale.

A successful Pay transaction creates exactly one new PAID order, changes the existing ticket's current `order_id`, inserts an immutable `auction_sale` receipt and `order_ticket_history`, marks the auction COMPLETED and creates addressed notifications. No new seat/ticket is issued. Other tickets, old order owners, statuses and order totals remain intact. Seller history displays transferred tickets with `transferred: true`; only the new order contains the active ticket. Repeated resales create another order/history entry while keeping the original price. There is no QR feature in the existing application; this stage does not introduce one.

Unpaid ordinary wins become PAYMENT_EXPIRED; the ticket stays with the seller and can be listed again subject to existing event/time rules. No runner-up is selected. There is one immutable violation per auction, unless a confirmed internal payment-processing incident exempts that buyer. Expiring or cancelling a Buy Now reservation does not create an unpaid-win violation.

Buy Now works for a non-seller on an ACTIVE auction even when there are bids or auto-bid settings, including the current leader. It reserves for one buyer until `min(reservedAt + 10 minutes, endsAt)` and sets BUY_NOW_PENDING. Manual/automatic bids and competing reservations cannot execute while pending. The existing bids and enabled auto-bid settings remain. Cancel/timeout resumes ACTIVE without extending `endsAt`, or applies ordinary scheduled completion if that deadline has passed. Successful Buy Now deactivates settings and notifies other bid/auto-bid participants.

All authoritative times come from the PostgreSQL UTC clock. Payment and reservation deadlines are checked again after potentially blocking ticket/order/event locks. Row locks serialize Pay/reserve/cancel/expiry, receipts are unique per auction, command keys are unique per actor, and a persisted reservation token rejects delayed requests targeting a later reservation by the same buyer. The due worker resumes after restart and uses `SKIP LOCKED`; direct reads/mutations settle due state, and catalog read projections enforce deadlines even before a worker commits.

## API

Every mutation below requires authentication and an UUID `Idempotency-Key`. Actor, prices, ownership and eligibility are resolved by the server, never accepted from request fields.

| Method | Path | Body | Result |
| --- | --- | --- | --- |
| POST | `/api/auctions/{id}/buy-now` | none | Extended AuctionResponse |
| POST | `/api/auctions/{id}/buy-now/cancel` | `{ "reservationId": "UUID" }` | Extended AuctionResponse |
| POST | `/api/auctions/{id}/pay` | none for WIN; `{ "reservationId": "UUID" }` for Buy Now | Extended AuctionResponse |
| GET | `/api/auctions/eligibility` | — | `{ unpaidWins, threshold, banDays, restrictedUntil, serverTime }` |
| GET | `/api/auctions/notifications?page=0&size=20` | — | AuctionPage of addressed notifications |
| POST | `/api/auctions/notifications/{id}/read` | none; key not required | 204; idempotent |

New AuctionResponse fields: `buyNowDeadline`, `buyNowReservationId`, `buyNowReservedByMe`, `canBuyNow`, `canPay`, `canCancelBuyNow`, `paymentAmount`, `sellerAmount`, `platformCommission`, `buyerOrderId`, `paidAt`, `auctionRestrictionUntil`. Times are ISO UTC instants. Reservation deadline is public, reservation ID is returned only to its current owner. Pay availability/amounts are returned to the buyer with the current obligation; completed sale allocations are visible to that sale's buyer/seller. `buyerOrderId` is returned only to its buyer and survives reload/retries. Bid identities and private automatic ceilings remain absent from public responses. `canBid` is false while pending, closed or restricted. Auto-bid configuration must follow the same active/eligible rule.

Pay of an already completed auction by its buyer returns 200 with the same receipt/order, including a new idempotency key. A replay of an old reservation command returns current state without creating another reservation. Reusing an actor's key for a different operation/payload returns 409 IDEMPOTENCY_CONFLICT.

Relevant errors: 409 SELF_BUY_FORBIDDEN, AUCTION_CLOSED (also competing reservation), RESERVATION_MISMATCH (foreign/stale/missing token), PAYMENT_EXPIRED, EVENT_CANCELLED, TICKET_NOT_ELIGIBLE; 404 AUCTION_NOT_FOUND for foreign ordinary payment/order/notification; 403 AUCTION_RESTRICTED for temporary auction restrictions; existing ACCOUNT_BANNED and RESTRICTION_CHECK_UNAVAILABLE guards apply to new participation. Existing obligations may be paid despite either auction or global ban. Malformed keys/bodies return 400, unauthenticated personal routes return 401. Personal responses use `Cache-Control: private, no-store`.

Notification records contain `{id, auctionId, type, message, createdAt, readAt}` and only the authenticated recipient can list/read them. Types: AUCTION_WON, PAYMENT_EXPIRED, AUCTION_SOLD, BUY_NOW_COMPLETED, AUCTION_RESTRICTED, AUCTION_RESTRICTION_LIFTED. These are stored addressed stage-5 notifications, not the full later notification platform.

Existing GraphQL `getOrders`, `getUpcomingOrders`, `getPastOrders` and `getOrderById` retain order history. `Ticket.transferred: Boolean!` distinguishes historical ticket membership. `/my-orders/{buyerOrderId}` is the client order page; GraphQL `getOrderById(id)` enforces its owner. `totalPriceExact` retains exact local payment total.

## Unpaid-win policy and system failures

Configuration: `seatlock.auctions.unpaid-win-threshold` defaults to 3; `seatlock.auctions.restriction-days` defaults to 7. A ban blocks creation, manual bids, automatic responses/settings and Buy Now independently of global moderation. It does not change `app_user.account_status`, ordinary purchase eligibility or existing payment obligations. Violations across different auctions serialize on the winner account; one threshold crossing creates one restriction. After `ends_at <= serverTime`, `restrictedUntil` is null and the current count starts after the last ended restriction. Violation occurrence is the persisted payment deadline, so delayed recovery cannot count old obligations again after an ended restriction. Immutable violation and restriction rows retain all previous cycles, start/end timestamps and reasons. Scheduler execution is not required for restriction expiry.

`AuctionPaymentCommands` catches actual server database/transaction processing failures after rollback and records `auction_payment_incident` in another transaction after verifying the persisted obligation. Ordinary validation/authorization/late requests do not create incidents; there is no client exemption switch. Counts exclude matching confirmed incidents. If an expiry committed in the narrow failure-recording interval and created a restriction, an immutable reversal record lifts the invalid restriction while retaining the original audit. Other already confirmed violations remain.

Operational limit: a total PostgreSQL outage cannot durably record its own incident; a process crash can also interrupt failure recording. This is logged with the auction ID and requires server-side operational reconciliation of confirmed incidents before attributing blame. No client report can self-exempt. Local Pay can safely be retried after service recovery. Migration rollback is for an expendable environment before adopting real stage-5 history, since rolling it back drops the new receipt/audit tables.

## Validation and manual acceptance

Automated PostgreSQL cases cover exact WIN/Buy Now totals, historical-price preservation, one-ticket transfer and repeat resale, preserved multi-ticket seller orders, foreign/late/replayed requests, reservation cancellation/timeout/resumption, process reconstruction, addressed notifications, bans/counter reset/ordinary checkout and auto-bid exclusion. Concurrent cases cover competing reservations, duplicate payments, cancel versus Pay, Pay versus expired deadline and workers, and several unpaid auctions for the same buyer. Failure injection before order creation and after ticket transfer verifies full rollback and server-only exemption recording.

Tests use only expendable PostgreSQL at `127.0.0.1:55439/auction_models_test`, with generated schema names per test. Enable with:

```sh
SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -Djooq.codegen.skip=true \
  '-Dtest=*Test,!SeatlockApplicationTests' test
```

The generic application context smoke test is excluded because its default configuration targets running application dependencies. Cross-service and external model smoke tests remain opt-in.

Manual acceptance with separate seller/buyer/participant sessions:

1. Win an auction normally; verify the one-hour server deadline, seller ticket lock, exact amount and Pay. Reload and retry: same order, exactly one active ticket, original order retained as transferred, other tickets unchanged.
2. Reserve Buy Now after bids exist: other sessions cannot bid/configure auto-bid/reserve; reload preserves the current reservation. Cancel, verify original bids/end time, reserve again and reject an old token. Pay and verify 875/750/125 for original 500, seller history, buyer order and participant notice.
3. Let reservation expire before/at endsAt: resume ordinary bidding/completion without extensions and without a strike for the reserving user. Let ordinary winner miss payment: no transfer/runner-up; seller can relist and sees a notice.
4. Miss three different ordinary wins; verify auction-only restriction, ordinary checkout and payment of earlier obligations. Confirm the UI uses the server restriction expiry and resets the current count after seven days while preserving audit rows.
5. Stop/restart only an isolated test application across reservation/win deadlines; verify worker recovery, one receipt/violation and persisted notifications. Inject a server write failure only in the isolated DB: ticket/order writes roll back, an internal incident exempts that win, and retry remains safe.

# Notifications — iteration 3, stage 7

The inbox is a reusable persisted module. Notifications use English, contain no account identities belonging to other bidders and never include automatic bidding ceilings. Domain writes occur in the same PostgreSQL transaction as their triggering change. Only committed inbox state is visible through REST/SSE. PostgreSQL is the supported application database; the PostgreSQL-only migration is skipped by older H2 moderation tests.

## API and client contract

All routes require the existing `accessToken` HttpOnly cookie (fetch `credentials: include`) or an Authorization bearer header. A user ID supplied by the client is ignored: ownership comes exclusively from the authenticated principal. Responses use `Cache-Control: private, no-store`. Cross-origin PATCH is enabled in existing credentialed CORS configuration.

- `GET /api/notifications?page=0&size=20` — `{content,totalElements,totalPages,number,size,unreadCount,revision}`. Page is zero based; size is 1–100. The unread count covers the entire inbox. Count and page use one repeatable-read snapshot. Ordering: createdAt descending, ID descending.
- Notification: `{id,type,title,message,createdAt,read,readAt,entityType,entityId,link}`. Instants are ISO UTC; `readAt` is nullable. Links are local application paths (`/auctions/:id`, `/my-orders/:id`, `/event/:id`). IDs in the response identify the notification and linked entity, never another recipient.
- `GET /api/notifications/unread-count` — `{unreadCount,revision}`.
- `PATCH /api/notifications/:id/read` and `PATCH /api/notifications/read-all` — `{unreadCount,revision}`. Repeating either is safe. Another user's notification produces 404. Read-all marks the unread notifications visible when its UPDATE starts; subsequently committed notifications remain unread.
- `GET /api/notifications/stream` — fetch-based `text/event-stream` with the same cookie/header authentication, never tokens in a URL. Event `notifications-changed`, SSE ID `revision`, JSON `{unreadCount,revision}`. A state event is sent immediately, then after changes; comments keep the connection alive. Connection lifetime is at most 55 seconds before a fresh authenticated reconnect. Nginx buffering is disabled by the response header; deployment proxies must allow streaming.

SSE is a real server-pushed invalidation channel, backed by a one-second committed PostgreSQL state check. It deliberately sends authoritative inbox state instead of claiming exactly-once transport of individual transient events. The frontend refreshes history/count on revision change and reconnect. Durable notification rows cover offline periods, restarts and missed pushes. `revision` is the opaque pair `total:unread`: inserts and read transitions are monotonic, so each visible change changes the pair without sequence/commit-order gaps. Clients must treat it as opaque and must not infer the number of events from it. Notifications cannot be deleted or marked unread by these APIs. No additional broker, outbox, transient event replay cursor or per-user cross-auction counter lock is required.

The legacy `GET /api/auctions/notifications` and POST read route remain supported. Migration copies their existing IDs, messages, created/read timestamps and event keys. A PostgreSQL trigger bridges legacy payment writers and old read writes to the new table atomically; the current legacy read/list API uses the unified read status. Old events are not re-emitted by a migration or application startup. Generic notifications appear in the new API; legacy history keeps its original auction/payment scope. Explicit schema rollback copies legacy read statuses back before dropping stage-7 tables; like the existing payment rollback, it discards data introduced by the reverted stage and is unsuitable for preserving stage-7 history in production.

## Events and recipients

| Type | Recipient / trigger |
| --- | --- |
| NEW_BID | Seller, for each actual manual or automatic bid |
| OUTBID | Previous leader when a different user takes the lead |
| AUTO_BID_LIMIT_REACHED | Owner of each exhausted auto-bid configuration version; no amounts in content |
| AUCTION_ENDING_SOON | All bid/auto-bid participants while the auction is still ACTIVE |
| AUCTION_WON / AUCTION_LOST | Winner / all other participants at auction completion |
| PAYMENT_REQUIRED | Winner, only while the original one-hour deadline is still in the future |
| PAYMENT_EXPIRING_SOON | Winner, while awaiting payment with an unexpired deadline |
| AUCTION_SOLD | Buyer and seller, retaining existing addressed payment/sale messages, including Buy Now |
| BUY_NOW_COMPLETED | Other participants, reusing the existing Buy Now outcome instead of a duplicate loss notice |
| PAYMENT_EXPIRED | Seller and unpaid winner, reusing the existing notices |
| AUCTION_NO_BIDS | Seller after completion without bids |
| AUCTION_VIOLATION | Unpaid winner after a newly recorded violation |
| AUCTION_RESTRICTED / AUCTION_RESTRICTION_LIFTED | Affected participant, reusing existing restriction notices |
| EVENT_REMINDER | Current owner of each paid, SOLD ticket, linked to the current order |
| WAITING_LIST_TICKET_AVAILABLE | Subscriber snapshot provided by the future waiting-list module |

Auction/payment transitions are serialized by the existing auction/account/ticket locks. Bid IDs, auto-bid configuration update versions and existing `(user,auction,type)` keys provide durable deduplication. Replays, concurrent duplicate commands and process restarts create no extra inbox events. Event reminder keys include ticket, order and event start; resale therefore addresses the current owner. Ticket → order → event locks serialize ownership/state checks with payment transfers. Cancelled or already started events are skipped.

Waiting List does not exist in this repository. No subscription model, UI or next-stage business logic was added. `WaitingListNotifications.ticketAvailable(ticketId, availabilityEvent, subscribers)` is a real reusable server-side integration point, requires an existing transaction (`MANDATORY`), locks and validates an AVAILABLE ticket, accepts the future module's addressed subscriber snapshot, and deduplicates the availability event. A PostgreSQL contract test exercises it. The future module must call it in the transaction that makes a valid ticket available and supply a durable unique transition ID; it remains responsible for subscription eligibility.

## Configuration and reminders

| Property | Default |
| --- | --- |
| seatlock.notifications.auction-ending-minutes | 10 |
| seatlock.notifications.payment-expiring-minutes | 10 |
| seatlock.notifications.event-reminder-hours | 24 |
| seatlock.notifications.reminder-delay-ms | 1000 |
| seatlock.notifications.stream-delay-ms | 1000 |

All thresholds must be positive. Auction/payment reminders lock and recheck the auction; ticket reminders lock and recheck the current paid owner and event. Several instances can run jobs: SKIP LOCKED avoids waiting and unique event keys make retries safe. Candidate queries exclude delivered reminders and process bounded batches. Short auctions also check the ending threshold synchronously when participants bid or set automatic bidding. A delayed worker skips obsolete reminders after completion, Buy Now, payment expiry, payment completion, cancellation or event start; it does not invent a fresh one-hour payment deadline. Event wall-clock times use the application's existing Europe/Prague zone and convert to UTC for comparisons.

## Manual verification

1. Sign in as a seller and two buyers in separate browser contexts. Create an auction; place a manual bid and enable competing automatic bidding. Check seller NEW_BID, previous-leader OUTBID and only the exhausted configuration owner's limit notice. Confirm no private ceilings or other account identifiers appear in payloads.
2. Open the inbox in two tabs. Mark one notification read and then all read. Both tabs and the header count should converge through SSE; paging through history must not change the full unread count. Request another user's notification ID and expect 404.
3. Disconnect a buyer, trigger events, then reconnect. All missed notifications must appear exactly once in history. Reload or restart the backend and repeat idempotent bid/payment commands; history and read status must remain unchanged.
4. Exercise timed completion, maximum-price completion, no bids, successful winner payment, Buy Now with other participants, unpaid winner and the configured restriction threshold. Check the recipient/type matrix above and the existing payment outcome notices.
5. In isolated fixtures, move an auction into its ending window, then into its payment reminder window. Run several reminder workers concurrently. Confirm one reminder per recipient; pay or Buy Now and confirm no later obsolete reminder.
6. Place a paid event within 24 hours. Confirm reminder to the ticket's current owner. Resell the ticket and run the worker again; the new owner receives an order link. Cancel/start the event and confirm no new reminder.
7. Upgrade a database containing legacy read/unread auction notifications. Compare IDs, dates, message text, read status and counts before/after; confirm no replay. Never apply fixture mutations to the user stack.

The opt-in `NotificationBrowserFixture` test main serves the real notification controller/service/stream and cookie JWT filter on 18088, using a fresh schema on the disposable PostgreSQL at 55439 only. It exposes a fixture-only authenticated emit endpoint for browser verification and writes a test cookie to a temporary credentials file. It is profile-gated and never part of production sources.

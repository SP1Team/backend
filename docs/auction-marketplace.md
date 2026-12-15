# Stage 6 — auction marketplace and personal views

Server branch: `feat/auction-marketplace`, from `feat/auction-payments`. Earlier uncommitted changes are retained. No commits, merges or pushes. No database migration or changes to the running application stack are required by this stage.

## Catalogue contract

`GET /api/auctions` returns all currently available auctions (`ACTIVE` and `BUY_NOW_PENDING`) by default. Expired reservations and deadlines are projected from the database clock, including before the lifecycle worker catches up. Explicit `status` remains supported for compatibility. `activityId` and the existing search and sort names remain supported.

All filters combine with AND on the server, before pagination and the exact `total` count:

| Parameter | Meaning |
| --- | --- |
| `q` | Case-insensitive literal substring of the event name, trimmed, up to 255 characters |
| `city` | Case-insensitive exact city name, trimmed, up to 255 characters |
| `category` | Case-insensitive exact category name, trimmed, up to 255 characters |
| `eventDateFrom`, `eventDateTo` | Inclusive ISO `YYYY-MM-DD` dates in the event's Europe/Prague calendar |
| `minPrice`, `maxPrice` | Inclusive current auction price bounds as exact decimal strings; nonnegative, ordered range |
| `sort` | `priceAsc`, `priceDesc`, `endsAt` ascending, or `createdAt` descending |
| `page`, `size` | Zero-based page; size 1–100; safe offset validation |

Every sort uses the auction UUID as a deterministic final tie-breaker. Count, IDs and returned projections use one PostgreSQL repeatable-read snapshot and one clock instant. A concurrent new listing appears on the next poll. Polling different pages can naturally observe changes between requests.

`GET /api/auctions/filters` returns `{ cities: string[], categories: string[] }`. Options are sorted and deduplicated across **all** currently active/reserved auctions, regardless of the catalogue page or selected filters. These are stored names, with no synthetic categories or cities. Empty combinations return an empty page with `total: 0`.

## Personal sections

All six endpoints require authentication, use the authenticated principal, accept the same filters and server pagination, and ignore caller-supplied `userId`. Rows retain the auction's historical seller; ticket ownership changing after payment does not reassign the seller of earlier auctions.

| Endpoint | Rows |
| --- | --- |
| `/api/auctions/mine` | All auctions created by this seller, any status |
| `/api/auctions/participating` | Auctions with this user's bids, an automatic bidding setting (including disabled), a currently live Buy Now reservation, or a win/purchase |
| `/api/auctions/won` | This user's ordinary wins, including payment expiry, and successfully paid Buy Now purchases; an uncompleted Buy Now reservation is not a win |
| `/api/auctions/awaiting-payment` | This user's payable ordinary wins, plus their own live Buy Now reservation; never someone else's obligations |
| `/api/auctions/sales-history` | Successfully completed sales by this seller, both ordinary and Buy Now |
| `/api/auctions/history` | Final `COMPLETED`, `EXPIRED`, `CANCELLED`, `PAYMENT_EXPIRED` auctions belonging to this seller or participant |

An ordinary win is payable until exactly one hour after the winning instant. `paymentDeadline` and `serverTime` supply the timer. Buy Now uses its existing separate `buyNowDeadline`, at most ten minutes and bounded by auction end. Expiry removes the row from Awaiting Payment even if the worker has not committed the transition. A pending ordinary payment is not yet in Auction History. Unpaid wins stay in Won and enter Auction History after expiry. Expired/released Buy Now reservations do not by themselves establish lasting participation; an existing bid/automatic setting still does.

The immutable sale receipt and auction seller snapshot preserve role-specific histories across repeat sales of the same ticket. Sale totals are `paymentAmount`, `sellerAmount`, `platformCommission`; current bidding price is not represented as the Buy Now receipt amount. `buyerOrderId` remains available only to the actual buyer. There is no actual payment gateway or bank transfer in this stage.

## Detail and live reads

Existing owner-only `/my-tickets` previews already provide the ticket/event/place information, server-computed starting price, ceiling, increment, Buy Now breakdown, eligibility and maximum available duration. Creation still accepts only ticket ID and duration and rechecks the rules transactionally.

Auction responses now also include:

- `bidCount`: all accepted manual and automatic bid rows;
- `participating`: participation of the current viewer only;
- `activityDescription`, `category`: actual stored event information;
- `leaderLabel`: `Bidder N` or null if no bid leader exists.

Each history item now includes `bidderLabel`. Labels are local to an auction and assigned in the order of each account's first accepted increasing bid amount. They stay stable when another bid is accepted, including automatic bids sharing a timestamp. They convey no account ID, email, cross-auction handle or automatic ceiling. A spectator can see a leader change and connect the leader to the anonymous bid history. Existing `leading` and `own` describe only the requesting viewer.

The seat model contains a hall, row and seat number, but no sector. No sector or other fake venue field was introduced.

Existing polling is sufficient: refresh detail, count/history, personal rows and own automatic setting after commands, periodically, and after reconnect/focus recovery. Every auction response uses `Cache-Control: private, no-store`. The bid history keeps its compatible ascending chronological/amount order and server pagination; later bids can appear on later pages. The client must refresh its visible page and total. No extra websocket/network service was added.

## Verification

Targeted and broad regression results are recorded in the accompanying implementation report. Tests use disposable PostgreSQL schemas only on `127.0.0.1:55439/auction_models_test`, never the application's database on 55434. The generic context-load smoke test is excluded because it targets configured external dependencies. External-model and live cross-service smoke tests remain opt-in.

## Manual acceptance scenarios for the final shared checklist

1. As a seller, choose a paid unused ticket. Check actual event/city/hall/row/seat, the 90% start, 1% step, 150% maximum and 175% Buy Now, seller/commission breakdown and max duration bounded by event start minus four hours. Try an invalid duration and a ticket owned by someone else; the server must reject them.
2. Create more active auctions than one catalogue page in different cities/categories/dates/prices. Combine every filter and visit later pages. Compare exact count and every sort. Search an event initially absent from page one. Verify that filter options include its city/category.
3. Open an auction as seller, buyer and anonymous spectator in separate sessions. Place manual/automatic bids. Observe price, next minimum, count, history and leader label update. Match the label to history. Refresh/reconnect and verify the authoritative state returns. No foreign account ID or ceiling may appear in responses.
4. Observe a live Buy Now reservation in the catalogue. Only its buyer sees the reservation token and Awaiting Payment row. Expire/release the reservation; the original auction resumes where valid, with its bids intact.
5. Close an ordinary auction without running the worker first. Verify the actual winner sees Won and Awaiting Payment with the same one-hour deadline. The seller and unrelated buyer must not see the obligation. After the deadline, it disappears from Awaiting Payment and appears as PAYMENT_EXPIRED in that winner's and seller's Auction History.
6. Pay an ordinary win, then pay Buy Now without ever placing a bid. Verify Won/participation/history for the real buyer and Sales History for the historical seller, with correct receipt totals. Neither unrelated account sees these rows or the buyer order ID.
7. Resell the acquired ticket to a third account. Verify the first seller's earlier sale remains unchanged; the intermediate buyer has both an earlier purchase and their later sale; the third account sees only their own purchase. Check server pagination in all six sections.
8. Check cancellation, no-bid expiry, disabled automatic bidding and expired reservation boundaries. Cancelled/expired listings leave the default catalogue. History contains only authorized rows and live pending payments are absent from Auction History.

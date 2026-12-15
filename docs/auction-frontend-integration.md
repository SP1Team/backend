# Auction frontend integration

> Stage 5 local Pay, Buy Now reservations, ownership history and restrictions supersede the earlier payment placeholders below. See [auction-payments.md](auction-payments.md).

The server checkout, pricing, bidding, completion and payment reservation rules remain those in
`auction-backend.md`. This integration adds only the data the frontend needs; the frontend never
chooses price ratios, minimum valid bids, eligibility, auction status or permission to act.

## Exact JSON prices and action hints

All money fields of AuctionResponse, AuctionBidResponse and AuctionTicketResponse are plain decimal
**strings**, or null where unavailable. `AuctionDecimalSerializer` preserves every digit and avoids
exponent notation, including tiny amounts. The server continues to use BigDecimal/NUMERIC internally.
Bid input accepts decimal strings. Existing primary-sale GraphQL Float contracts are unchanged.
The auction currency display is Kč/CZK; there is no conversion.

AuctionResponse retains previous fields and adds `hallName`, `city`, `rowNumber`, `seatNumber`,
`nextBidAmount`, `canBid`, and `canCancel`. The next amount is the exact current minimum accepted bid,
or null after closure/when no bid remains within the ceiling. Action flags include the authenticated
viewer's current account restriction and relationship to the auction. Anonymous viewers can read
the catalog/history but cannot act. All hints are rechecked transactionally by the existing commands.
No bidder names, emails, participant UUIDs or private automatic bid settings are exposed.

## Owner's ticket picker

`GET /api/auctions/my-tickets?page=0&size=20&ticketId=optional-UUID` requires the existing JWT/cookie
and returns `{items,total,page,size}`. The owner is always taken from the authenticated principal;
requesting somebody else's ticket, including by its exact UUID, returns an empty page. Without
`ticketId`, the page contains the owner's future event tickets. With an exact `ticketId`, a past
owned ticket can also be shown with its ineligibility reason, allowing links from order details.
Existing order detail APIs already expose concrete ticket UUIDs and row/seat numbers.

Each item includes ticketId, orderId, activityId, activityName, eventStartsAt, hallName, city,
rowNumber, seatNumber, ticketType, ticketStatus, orderStatus, originalPrice, startingPrice,
minimumIncrement, maximumPrice, buyNowPrice, buyNowSellerPayout, buyNowPlatformCommission,
eligible, ineligibilityReason, maxDurationSeconds, auctionId and serverTime.
Prices are based only on the immutable purchase snapshot; absent snapshots produce null previews.
`maxDurationSeconds` is an integer upper bound for a new duration at serverTime, capped at 86400;
zero means there is no positive whole-second duration left in the event safety window.
`auctionId` points to an existing unfinished auction when present.

Ineligibility codes are ACCOUNT_BANNED, RESTRICTION_CHECK_UNAVAILABLE, TICKET_NOT_ELIGIBLE,
EVENT_CANCELLED, EVENT_TOO_CLOSE, ORIGINAL_PRICE_UNAVAILABLE, TICKET_ON_AUCTION, or null.
These are read-only hints; POST creation rechecks all current rules under locks.
This personal route is matched before the public detail wildcard and returns 401 without auth.

Polling can use GET with server-side q/status/sort/page/size, plus GET detail/history. Each response
contains authoritative UTC instants and serverTime for countdown synchronization. Mutations still
need a UUID Idempotency-Key; retry the same uncertain command with the same payload and key.

## Deployment and test data

Deploy the matching Java and socket source with the existing database and persistent Redis
volumes. Both services require the same strong internal token and compatible JWT configuration;
provide credentials through private runtime configuration. Preserve existing port bindings,
networks and restart policies. Apply only the normal Liquibase migrations.

Creating an event with `priceZones: []` does not automatically create offers. An authorized
ADMIN/ORGANIZATION can assign offers using the existing `setOffers` mutation, then purchase a
new ticket through normal checkout. Run mutation acceptance scenarios only on disposable test
data. This stage does not add a demo seed or a new business workflow.

## Verification

```sh
SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -Djooq.codegen.skip=true \
  '-Dtest=*Test,!AssistantDialogueSmokeTest,!ModerationCrossServiceTest' test
```

Coverage adds exact plain-string serialization; owner-only/paginated/exact-ticket access;
legacy/past/unfinished/banned ticket eligibility; action flags/next minimum; private route auth/CORS;
and a real event-without-prices → setOffers → checkout → snapshot → auction scenario.
Production endpoints were checked read-only: public empty ACTIVE catalog 200, anonymous my-tickets
401, CORS preflight 200, sockets without token 401, and sockets-to-Java gRPC connectivity.

Final server verification: 278 tests passed, zero failures/errors/skips. Java and Go Docker images
built successfully during stage verification.

# Stage 5 implementation report — 2026-12-14

Developed in the shared working tree with preceding stages; the iteration is published as one aggregate commit. Stage verification did not change the application database or running user services.

Implemented local Pay without payment integration, actual charges, wallet or actual seller payouts. Ordinary wins are payable for one hour; Buy Now uses a persisted owner/token reservation for at most ten minutes, bounded by the auction end. Exact amounts are server-calculated; successful checkout atomically creates a PAID order, moves precisely one existing ticket, preserves original price and order membership history, stores an immutable receipt and notifies the relevant accounts. Expiry returns control to the seller without a runner-up. Existing QR functionality was absent, so none was added.

Unpaid ordinary wins have one audited violation per auction. Configurable 3-win/7-day restrictions apply independently of global moderation, including automatic responders; ordinary checkout and existing payment obligations remain available. Historical violations are timestamped by the actual deadline, so delayed recovery cannot count an old obligation again in a later restriction cycle. Confirmed server database/transaction failures are recorded internally after rollback and exempt only the relevant ordinary obligation. A failure-recording/expiry race can reverse an invalid restriction without erasing its audit.

Primary implementation files:

- `service/AuctionService.java`, `AuctionPaymentLedger.java`, `AuctionPaymentCommands.java`: lifecycle, transactional Pay, receipts/reservations, restrictions, addressed notifications and internal incident handling.
- `repository/AuctionRepository.java`, `AutoBidRepository.java`: recovery/due selection and automatic responder restrictions.
- `controller/AuctionController.java`, `security/SecurityConfig.java`: principal-bound API and authenticated personal endpoints.
- `dto/AuctionResponse.java`, `AuctionPaymentRequest.java`, `AuctionEligibility.java`, `AuctionNotification.java`: exact/private API contract.
- `repository/OrderRepository.java`, `dto/OrderTicketResponse.java`, `graphql/OrderResolver.java`, `resources/graphql/user.graphqls`: preserved seller history and `transferred` membership for both order lists and details.
- `resources/db/changelog/v4.0/04-auction-payments.xml`, `auction-payments.sql`, `changelog-master.xml`: persisted reservations, immutable receipts/ownership history/violation/restriction history, reversals, incidents and addressed notifications; rollback on disposable schemas verified.
- Removed the obsolete `AuctionBuyNowCompletion` / `BuyNowPaymentVerifier` placeholders. Their future external integration is superseded by local Pay.

The complete endpoint, field, error and manual acceptance contract is in `docs/auction-payments.md` and was agreed directly with the client agent. Reservation IDs are private to the current buyer; automatic ceilings remain private; notification reads are scoped to the principal; completed buyer order IDs are private to their buyer. The client order path is `/my-orders/{buyerOrderId}`. Historical order tickets expose `transferred: true` and cannot authorize resale by the old seller.

Validation completed:

- Production and test compilation passed.
- Safe broad regression command (`SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -q -Djooq.codegen.skip=true '-Dtest=*Test,!SeatlockApplicationTests' test`): 343 tests, 341 passed, 2 opt-in skipped, zero failures/errors.
- After final incident-scope/recovery refinements, the complete `AuctionPaymentsPostgresTest`: 23 passed, zero failures/errors/skips. It includes the newly added four tests after the broad suite.
- `git diff --check` passed.
- PostgreSQL tests used fresh schemas only on disposable `127.0.0.1:55439/auction_models_test`. Other integration tests used their existing isolated H2 setups. The generic context-load smoke test was excluded because it targets real configured dependencies; cross-service and external-model smoke tests were not enabled.

Verified concurrent behavior: one winning Buy Now reservation; duplicate Pay creates one receipt/order/transfer; Pay versus cancel yields either an intact resumed auction or one complete sale; Pay versus elapsed deadline and simultaneous workers yields no transfer and one violation; waiting for a ticket lock cannot extend the payment window; four different unpaid auctions for one buyer produce exactly four violations and one restriction. Repeat resale preserves the original 500 price and each historical order, and yields 875/750/125 for Buy Now. A restricted auto-bidder does not respond. Ordinary checkout and already won payments remain possible. Injected failures before order creation and after ticket transfer roll back every payment write. The same key can be retried successfully after service reconstruction. A confirmed failure crossing the deadline remains exempt, while a failed Buy Now does not exempt a later ordinary unpaid win.

Known operational boundary: an unavailable PostgreSQL database cannot durably store its own outage, and a process crash can interrupt the separate after-rollback incident transaction. Such failures require server operational reconciliation from confirmed evidence; the client cannot toggle an exemption. Persisted lifecycle/reservations, receipts, restrictions and notifications recover normally after restart. No real money movement or payout is claimed. Stage 6 was not started.

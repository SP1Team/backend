# Stage 6 server report — 2026-12-14

Developed in the shared working tree with the preceding stages; the iteration is published as one aggregate commit. The running Seatlock API, database, sockets, Redis and Elasticsearch were not changed or restarted. This stage adds no database migration or network service.

The initial gap review found the owner ticket picker, exact pricing/duration previews, transactional creation/bidding/automatic bidding/Buy Now/payment, public anonymous bid history and payment privacy already present. The missing parts were combined marketplace filters and their options, distinct personal history endpoints, an actual bid count/event description/category, and a public anonymous leader marker.

Implemented:

- Combined event-name/city/category/event-date/current-price filtering before pagination and exact count; validated ranges and bounded inputs. Existing sorting is preserved with deterministic UUID tie-breakers. The default catalogue includes effective ACTIVE/BUY_NOW_PENDING listings only. The options endpoint derives sorted unique cities/categories from all live listings.
- Repeatable-read catalogue/history snapshots so concurrent writes cannot make one response's count disagree with its rows. Status/deadline projections use one clock instant and work before the lifecycle worker catches up, including expired/missing Buy Now reservations.
- Six principal-bound personal endpoints. Won includes actual paid Buy Now purchases and expired ordinary wins; Awaiting Payment includes only the viewer's live obligations/reservations; Sales History uses historical seller plus COMPLETED; Auction History contains final seller/participant rows. Original mine/participating routes remain compatible. Repeat sales preserve every historical buyer/seller role.
- Real event description/category, bidCount and the current viewer's participation. Anonymous auction-local `Bidder N` labels link history and leader without an account ID, email, global handle or automatic ceiling. Label assignment follows the first increasing accepted bid amount and remains stable for simultaneous automatic bidding timestamps.
- Existing polling/no-store API behavior retained, with no websocket/server addition. The actual model has no sector, so none was fabricated.

Files changed for this stage:

- `src/main/java/cz/fit/cvut/seatlock/controller/AuctionController.java`
- `src/main/java/cz/fit/cvut/seatlock/service/AuctionService.java`
- `src/main/java/cz/fit/cvut/seatlock/security/SecurityConfig.java`
- `src/main/java/cz/fit/cvut/seatlock/dto/AuctionResponse.java`
- `src/main/java/cz/fit/cvut/seatlock/dto/AuctionBidResponse.java`
- `src/main/java/cz/fit/cvut/seatlock/dto/AuctionFilters.java` (new)
- `src/main/java/cz/fit/cvut/seatlock/dto/AuctionFilterOptions.java` (new)
- `src/test/java/cz/fit/cvut/seatlock/controller/AuctionHttpTest.java`
- `src/test/java/cz/fit/cvut/seatlock/service/AuctionMarketplacePostgresTest.java` (new)
- `docs/auction-marketplace.md` (contract, semantics and eight manual acceptance scenarios)
- This report.

Verification:

1. Production/test compilation passed with jOOQ generation disabled; generated sources and working database were not touched.
2. Targeted HTTP/PostgreSQL run passed: 23 tests (12 AuctionHttpTest + initially 11 AuctionMarketplacePostgresTest), zero failures/errors/skips.
3. Broad safe regression passed: `SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -q -Djooq.codegen.skip=true '-Dtest=*Test,!SeatlockApplicationTests' test` — 360 tests, 358 passed, two opt-in skipped, zero failures/errors. This includes earlier auction models, lifecycle/concurrency, automatic bidding, payments, restrictions, pricing, authorization and isolated application tests.
4. After adding a test that deliberately creates another listing **between count and page selection**, the final complete AuctionMarketplacePostgresTest passed 12/12 with zero failures/errors/skips. It proves count/items stay in one repeatable-read snapshot and the new listing appears in the next request. Only test code changed after the broad suite.
5. `git diff --check` passed.

The marketplace PostgreSQL suite exercises all combined filters, high precision inclusive current-price bounds, all sorts and exact pagination totals, live/expired reservations, delayed lifecycle transitions, one-hour ordinary payment deadline, expiry/removal from obligations, automatic/disabled participation, Buy Now without a bid, actual successful payments and repeat resale, historical seller/buyer isolation, anonymous leader changes, token/order/identity privacy, invalid ranges/scope/sort/offset, and full MockMvc → actual JWT security → PostgreSQL → Buy Now Pay → personal history serialization.

Tests ran on fresh disposable schemas in a separate temporary PostgreSQL 17 container at `127.0.0.1:55439/auction_models_test`. Every schema was dropped by the fixture. The first sandboxed attempt could not open localhost sockets or attach Mockito; the allowed unsandboxed retry ran successfully. An initial test fixture reused a unique hall address; the fixture was corrected and all tests then passed. No unresolved test failures remain.

Operational limits retained: polling may show a change after its next refresh; separate page requests can observe different database states; bid history preserves compatible ascending chronology, so later bids may be on later pages. The generic context-load smoke test and external model/live cross-service smoke tests were not run against user services. There is no actual payment gateway, bank payout or new sector model. Stage 7 and other stages were not started.

# Stage 7 — notifications implementation report

This stage was developed in the shared working tree with the previous stages; the iteration is published as one aggregate commit.

## Delivered

- Reusable persisted notification inbox with recipient ownership, type, title, content, timestamps, read status and linked entity; indexed history and unread lookups; stable business-event deduplication.
- PostgreSQL migration preserves all stage-5 notification IDs, content, dates and read status. Legacy payment writers remain atomic through a compatibility trigger. Current legacy list/read endpoints use the unified read status; no historical event replay occurs on upgrade/restart.
- Private paginated history, full unread count, idempotent read-one/read-all; cookie/header-authenticated real SSE with authoritative committed-state revisions and offline/reconnect reconciliation. Existing credentialed CORS accepts PATCH. No tokens in URLs.
- Seller bid notices, displaced-leader notices, private auto-limit notices, winner/loser/payment requirements, existing purchase/sale/Buy Now/unpaid/restriction notices, explicit violations and no-bid completion. Transactional reminders use configurable 10-minute auction/payment windows and a 24-hour event window; ticket reminders recheck current ownership. Concurrency and restarts are handled by locks, state checks and durable event keys.
- Waiting List is absent. Only its real transaction-required availability notification integration point and contract test were added. Subscription/next-stage functionality was not implemented.

Contract, event-recipient matrix, settings, migration behavior, architecture and manual scenarios: [notifications.md](notifications.md).

## Changed files

New implementation: `NotificationController`; `NotificationResponse`, `NotificationPage`, `NotificationState`; `NotificationPublisher`, `NotificationService`, `NotificationStream`, `NotificationReminders`, `NotificationReminderJob`, `WaitingListNotifications`; `v4.0/05-notifications.xml` and `notifications.sql`.

Integration: `AuctionService`, `AuctionPaymentLedger`, `SecurityConfig`, `changelog-master.xml`. Existing migration rollback test `AuctionBackendPostgresTest` now accounts for the additional migration. New tests: `NotificationsPostgresTest`, `NotificationHttpTest`; profile-gated test-only browser server `NotificationBrowserFixture`.

No production frontend, chatbot or generated jOOQ sources were changed by the server agent.

## Validation

- Compile and package passed: `./mvnw -o -q -Djooq.codegen.skip=true -DskipTests package`.
- Established safe broad suite passed: `SEATLOCK_AUCTION_POSTGRES_TESTS=true ./mvnw -o -q -Djooq.codegen.skip=true '-Dtest=*Test,!SeatlockApplicationTests' test` — **374 tests, 372 passed, 2 opt-in skipped, zero failures/errors**. Thirteen new notification tests cover event recipients/privacy, command replay, real transactions, uncommitted/rolled-back invisibility, concurrent dedup/read/reminders, migration of old history, full unread counts, ownership, stale-state suppression, resale, the Waiting List hook, cookie authentication, CORS, SSE state changes and reconnect.
- The first restricted run could not attach Mockito/open localhost; the allowed run succeeded. Regression checks exposed missing migration rollback metadata and a PostgreSQL-only migration guard; both were fixed, and the final full suite passed.
- Real joint browser smoke passed: production frontend on 3107 → streaming test proxy on 18087 → real notification controller/service/JWT filter/PostgreSQL on 18088. HttpOnly cookie authentication, initial history/count, two committed emitted events, mark-one/mark-all with final unread zero, forced stream disconnect and history catch-up/reconnect, anonymous 401, no URL tokens and no browser runtime errors. Browser evidence is retained locally outside the repository.
- PostgreSQL tests used fresh disposable schemas exclusively on `127.0.0.1:55439/auction_models_test`, in a separate temporary PostgreSQL 17 container. The application database on 55434 and the user's running containers were not touched. Test-only server/container were stopped after verification.
- `git diff --check` passed.

## Limits

SSE signals state changes after committed database checks, normally within one second. A persistent inbox, rather than transient transport replay, guarantees offline/restart recovery. Connections reconnect at most every 55 seconds to revalidate authentication. Infrastructure must allow SSE streaming. No email/web-push channel, Waiting List subscription implementation or subsequent iteration stage was added. External-model/live cross-service opt-in tests and the application context smoke test that uses configured dependencies were not run. Explicit rollback of this stage drops newly introduced generic notification history, as documented; production history should be preserved by forward migrations.

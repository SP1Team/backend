# Этап 9 — Admin Analytics

Этап разрабатывался в общей рабочей копии с предыдущими этапами. Отдельных коммитов этапов не было; итерация публикуется одним совокупным коммитом.

## Реализация

- ADMIN-only `GET /api/admin/analytics`, защита HTTP и service method, private/no-store. Ответ содержит только агрегаты, названия/ID мероприятий; пользовательские email, имена, причины блокировок и платёжные идентификаторы не возвращаются.
- Все разделы пользователей, мероприятий, аукционов и финансов; KPI, сравнение равного предыдущего календарного периода, дневные продажи/регистрации и все семь статусов. Один согласованный PostgreSQL snapshot REPEATABLE READ; фиксированное количество агрегатных SQL запросов без N+1.
- Проверка дат backend: обе даты либо ни одной, от1900, inclusive Europe/Prague, не позже сегодняшнего дня, не больше366дней; отдельные UTC boundaries учитывают DST23/25часов. Сегодняшний интервал ещё не завершён: сравнение показывает текущую накопленную величину против полного предыдущего календарного интервала, это явно раскрыто в definitions.
- Первичный оборот из PAID заказов с исключением всех resale buyer orders. Исходный заказ учитывается даже после переноса всех его билетов. Историческое и текущее членство билета объединяется UNION, без повторного подсчёта. Вторичный оборот — каждая immutable sale receipt один раз; Buy Now его подмножество. Суммы NUMERIC/BigDecimal возвращаются точными decimal strings, включая17.4825/14.985/2.4975; средние и проценты округлены до двух знаков.
- Переиспользована серверная projection статусов marketplace: просроченные аукционы не остаются активными в аналитике при задержке worker. Никаких изменений статусов при чтении аналитики.
- Добавлены только будущие registered_at и наблюдение уникальных успешных credential logins по Prague-дням. Даты старых регистраций остаются NULL. Нет записи активности на polling/каждый запрос. Новые первичные checkout timestamps теперь UTC; прежние timestamps не переписаны.
- Failed local payments — частичная метрика distinct(auction_id,buyer_id) подтверждённых server-processing failure случаев обычного win-Pay, включая последующий успешный retry. Повторные attempts одного случая не считаются несколько раз. Ошибки доступа/бизнес-валидации и истёкшие выигрыши исключены; BUY_NOW failures и полный database outage источником не покрыты. Поле confirmedPaymentIncidents — совместимый алиас той же величины; интерфейс показывает одну карточку.

Контракт и определения: [admin-analytics.md](admin-analytics.md).

Основные файлы: AdminAnalyticsController, AdminAnalyticsResponse, AdminAnalyticsService, AdminAnalyticsRepository, v4.0/07-admin-analytics.xml. Смежные изменения: UserRepository.recordSuccessfulLogin, AuthService.login, OrderService checkout UTC; общий AuctionRepository.effectiveStatus и делегирование из AuctionService.

## Проверки

Изолированный PostgreSQL16 на loopback55439, tmpfs, отдельная случайная схема на каждый тест; пользовательская БД55434 в тестах не использовалась. Реальные AuctionService/Pay операции: несколько цен, повторные перепродажи одного билета, пустой исходный заказ, обычная продажа и Buy Now, точная комиссия, продажа после server failure/retry, исключение business errors,7статусов, waiting demand, sold-out/occupancy, пустая БД, покрытие регистраций/login, UTC/Prague DST, серверные даты, роли и приватность.

- Итоговая полная регрессия и package: **401 tests, 0 failures, 0 errors, 2 skipped — PASS**. Последний прогон после exact NUMERIC correction. Targeted13analytics/security/date tests также PASS.
- Go `go test ./...`: PASS.
- Совместный реальный API18090 + клиент: desktop/mobile PASS; totals users3,transaction tickets2,primary500,secondary875,BuyNow875,commission125,seller750; failed local payments0/PARTIAL. Отдельный frontend тест подтверждает exact17.4825/14.985/2.4975.
- Два пропуска: `AssistantDialogueSmokeTest` (внешний LLM не запускался), `ModerationCrossServiceTest` (opt-in отдельный Go cross-service fixture). Регрессионные Java moderation HTTP/GraphQL/transactions и Go tests выполнены.
- Старый тест rollback миграций исправлен: число откатываемых changesets определяется относительно нужного changeset, а не жёсткой константой5. Полная загрузка Spring теперь проверяется на отдельной disposable PostgreSQL schema, с mock search repositories и случайным gRPC port, без пользовательского Elasticsearch.

## Ограничения

Исторических регистраций/логинов до observation нет; значения PARTIAL/UNAVAILABLE и unknownRegistrationDates честно раскрывают пробелы. Регистрации/login series относятся к существующим аккаунтам: удаление аккаунта удаляет его наблюдения; историческая численность не восстанавливается. Активность означает credential login, не просмотр со старым токеном. Snapshot users/blocked/active-auctions не имеют выдуманной динамики.

Legacy primary order timestamps не содержат timezone provenance; они не переписывались. Денежные receipt allocations не являются внешними банковскими выплатами; внешнего провайдера нет. Waiting List хранит только последний join каждого user/event; earlier rejoin history недоступна. Occupancy — текущая заполняемость событий, запланированных в периоде, а не исторический snapshot. Успех аукционов — paid COMPLETED/terminal cohort created-in-range, pending исключён; средняя индивидуальная наценка исключает original_price=0.

## Сценарии для ручного Excel

1. Guest/CUSTOMER/ORGANIZATION: admin analytics недоступна(401/403); ADMIN видит панель. В API нет персональных account/payment данных.
2. ADMIN: Сегодня/7/30/90/произвольный период; invalid/missing/reversed/future/>366дней отклоняются backend. Продажи за выбранный период и текущий snapshot пользователей имеют разные временные границы. Сравнение при baseline0 не выводитInfinity/ложный процент.
3. Проверять Primary и Secondary отдельно, BuyNow не прибавлять второй раз, Commission+SellerProceeds=Secondary. На изолированном контуре сумма500/875/125/750,потом повторная перепродажа увеличивает secondary на одну receipt и не увеличивает primary.
4. Выбор исторического диапазона до observation: регистрации/активность неполные/недоступны, не выдуманные0; неизвестные даты не backfilled. Новый credential login увеличивает active unique/day,повтор в тот же день не дублирует. Старый JWT polling не создаёт login activity.
5. Empty DB: counts0,empty rankings,averages/rates без знаменателяNULL; distribution содержит7статусов. Несколько реальных bids/paid/expired/cancelled/pending распределяются по cohort, без двойного подсчёта.
6. Только изолированная БД: вызвать подтверждённый server Pay failure,повторить,затем успешно оплатить — Failed local payments1/PARTIAL сохраняется,receipt ровно1,обычный access error/expiry не увеличивает показатель.
7. Waiting List demand latest join,top events/categories/cities,occupancy offered unique seats/sold out; cancelled/empty seat pool не входит в occupancy denominator. Обычный пользователь не может добавлять места/отменять события; эти изменения проверяет ORGANIZATION/ADMIN на специально разрешённых данных.

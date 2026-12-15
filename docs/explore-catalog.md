# Public Explore catalogue

Explore uses dedicated public GraphQL queries. Existing `getAllActivities`, `searchActivities`,
detail, favourites, order history, management and assistant behaviour is unchanged.

```graphql
query Explore($page: Int!, $size: Int!, $input: SearchInput) {
  getPublicActivities(page: $page, size: $size, input: $input) {
    content { id name date startTime endTime category { name } hall { city } }
    totalElements
    totalPages
    pageNumber
  }
  getPublicActivityCities(input: $input)
}
```

Pages are zero based; size is 1–100. Input is optional and accepts the existing `SearchInput`
fields: text, date, inclusive dateFrom/dateTo, startTime (at least this time), category and city.
Category and city match the stored names. Invalid date ranges and paging are rejected.

Both queries exclude cancelled events and events whose `(date + end_time) AT TIME ZONE
'Europe/Prague'` is at or before the captured database time. Ongoing events, sold-out events
and events whose sales are not open remain visible. Count and page use the same instant,
predicates and read-only repeatable-read database snapshot. Ordering is date, start time, UUID
ascending; the public predicate and all user filters apply before count and limit/offset.

Text search retains Elasticsearch multi_match over name, description and performerNames. Every
matching ID is read using a closed scroll iterator before SQL filtering/paging, so the default ES
result size and result window do not truncate catalogue pages. Search errors propagate as API
errors; they do not silently become empty results. SQL remains authoritative for lifecycle,
structured filters, count and ordering. The existing search index is read, never rebuilt here.

Cities are distinct, sorted and derived from all public matches for text/date/category/time,
ignoring the selected city and pagination. A city outside the current page can therefore be selected.

No migrations or application-data edits are required. Regression tests use only disposable
PostgreSQL 55439 schemas and mocked Elasticsearch. The new tests cover exact end boundaries,
Prague summer/winter transitions, ongoing/sold-out/unopened events, cancellation, all filters,
stable pagination beyond 200 matches, city facets, transaction snapshots, legacy visibility,
1205 streamed text matches, optional GraphQL input and validation.

Verification on 2026-12-15: full offline Maven package passed 413 tests (411 passed, two opt-in
external-provider/cross-service tests skipped), including isolated application-context startup.
The Dockerfile build also succeeded. No tests use the user's local application database.

Deployment must preserve the instance's existing environment, private port bindings, network,
mounts and restart policy. Use the project's standard deployment process and retain a rollback
image. Machine-specific rollout evidence is kept outside the repository.

# Admin dashboard — HTTP contract (kotlin-skeleton backend)

Audience: the frontend (react-skeleton `@skeleton/dashboard`). Backend module: `dashboard` (see [modules/dashboard.md](modules/dashboard.md)).
Conventions (envelope, error body, tokens): [account-http-contract.md](account-http-contract.md) section 0 — unchanged here.

## 0. Conventions

- Base path `/api/v1/admin/dashboard`. **Off by default**: the routes exist only when the app has `dashboard` and sets `skeleton.dashboard.admin.enabled=true`; otherwise every route below is `404`.
- Envelope and errors are the platform ones: `{ value | values, meta }`, errors `{ code, title, status, detail?, traceId, spanId, timestamp, errors?, data? }`. Branch on `code`.
- Needs the permission `dashboard.read` on every route: no token is `401`, a signed-in caller without it is `403 COMMON.FORBIDDEN` (checked before anything else, also for unknown ranking keys). The caller's permissions come from `GET /api/v1/auth/me` (`principal.permissions`, `["*"]` = full access).
- `from` / `to` are dates (`yyyy-MM-dd`) in the dashboard time zone (`range.zone`), both ends included; "today" is `from=to=<today>`. Both missing = today. Only one of them, a non-date, `from` after `to`, or more than 366 days → `400 DASHBOARD.RANGE_INVALID`.
- `interval` (the chart step): one day → `HOUR`, up to 92 days → `DAY`, more → `WEEK`. `previous` is the period right before, of the same length.
- No request calls an outside service: numbers come from short server caches (per project, 75 seconds for our own database), so a screen may poll every 60 seconds. Chart series are read with one query per tile, not one per chart step.

## 1. Overview

### GET /api/v1/admin/dashboard?from=2026-10-20&to=2026-10-26&compare=true

```json
{ "value": {
  "range":    { "from": "2026-10-20", "to": "2026-10-26", "zone": "Asia/Seoul", "interval": "DAY" },
  "previous": { "from": "2026-10-13", "to": "2026-10-19" },
  "metrics": [ {
      "key": "payment.net-revenue", "label": "Net revenue", "unit": "MONEY", "source": "db",
      "status": "OK", "freshness": { "kind": "LIVE", "asOf": "2026-10-26T05:00:00Z" },
      "value": [ { "amount": 120000, "currency": "KRW" }, { "amount": 990, "currency": "USD" } ],
      "previousValue": [ { "amount": 100000, "currency": "KRW" } ],
      "series": [ { "at": "2026-10-19T15:00:00Z", "value": 12000 } ],
      "previousSeries": [ { "at": "2026-10-12T15:00:00Z", "value": 9000 } ],
      "link": "/admin/payments" } ],
  "rankings": [ { "key": "cloudflare.referrers", "group": "traffic", "label": "Sources", "source": "cloudflare",
      "status": "NOT_CONNECTED", "freshness": null, "columns": ["Source", "Visits"], "rows": [ { "label": "google.com", "values": [120] } ] } ],
  "funnel": { "status": "OK", "steps": [ { "key": "account.signed-up", "label": "Signed up", "reached": 128, "rate": 1.0 } ],
              "reference": { "key": "cloudflare.visits", "label": "Visits", "value": 3200, "rate": 0.04 } },
  "waterfall": { "key": "payment.revenue-bridge", "label": "Revenue bridge", "link": "/admin/payments", "status": "OK", "freshness": { "kind": "LIVE", "asOf": "2026-10-26T03:00:00Z" },
      "currencies": [ { "currency": "KRW", "steps": [
        { "key": "gross", "label": "Before discounts", "amount": 18000, "kind": "START", "parts": null },
        { "key": "discount", "label": "Discounts", "amount": -3000, "kind": "DELTA", "parts": null },
        { "key": "paid", "label": "Paid", "amount": 15000, "kind": "SUBTOTAL", "parts": null },
        { "key": "refunds", "label": "Refunds", "amount": -1000, "kind": "DELTA", "parts": null },
        { "key": "net", "label": "Net revenue", "amount": 14000, "kind": "SUBTOTAL", "parts": null },
        { "key": "fees", "label": "Fees", "amount": -132, "kind": "DELTA", "parts": null },
        { "key": "payout", "label": "To be paid out", "amount": 13868, "kind": "TOTAL",
          "parts": [ { "key": "settled", "label": "Settled", "amount": 3868 }, { "key": "pending", "label": "Fee not known yet", "amount": 5000 },
                     { "key": "unreported.naverpay", "label": "naverpay", "amount": 5000 } ] } ] } ] },
  "flow": { "status": "OK", "columns": ["source", "reached"],
      "nodes": [ { "id": "source:google", "column": "source", "label": "google" },
                 { "id": "source:(unknown)", "column": "source", "label": "Unknown source" },
                 { "id": "reached:account.signed-up", "column": "reached", "label": "Signed up" },
                 { "id": "reached:payment.paid", "column": "reached", "label": "Paid" } ],
      "links": [ { "from": "source:google", "to": "reached:account.signed-up", "value": 80 },
                 { "from": "source:google", "to": "reached:payment.paid", "value": 12 },
                 { "from": "source:(unknown)", "to": "reached:account.signed-up", "value": 36 } ] } } }
```

- `previous`, `previousValue`, `previousSeries` are `null` unless `compare=true`. Even with `compare=true` a metric that says it cannot be compared (an app's own tile whose past values are not kept) has `previousValue` and `previousSeries` `null`: show "not comparable" instead of a delta. With `interval: HOUR` (one day) `auth-session.active` has a single point, the day's total — activity is recorded per day, not per hour. The built-in tiles are all comparable (`auth-session.active` counts distinct accounts from a daily activity record, so past periods use the same definition).
- `unit`: `PEOPLE` · `COUNT` · `MONEY` · `PERCENT`. Not money → `value` has one element with `currency: null`. Money → one element per currency, **never summed**; `amount` is an integer in the currency's smallest unit (won, cents …). The configured currency (`skeleton.dashboard.currency`) comes first, the rest by absolute amount, largest first.
- **`series` currency = `value[0].currency`** (one currency only, the same for `series` and `previousSeries`, so the two lines are always comparable). The server picks it once; the screen formats the chart with `value[0].currency`.
- **Money with nothing in the period is a zero line, not an empty list**: `value: [{ amount: 0, currency }]` with the configured currency (so the change against the previous period stays comparable), else the currency of the tile's stored target (§3b), else the currency of the previous period (and `previousValue` likewise when `compare=true`). `value: []` with status `OK` therefore only happens before any currency is known (no target, no configured currency and no money in this or the previous period) — show a dash, and a target form must ask for the currency. A non-money metric is never empty when `OK`.
- `PERCENT` values are **integers in basis points** (1% = 100, 38.2% = 3820); the screen divides by 100. The funnel `rate`s are plain fractions (0.5 = 50%), not basis points.
- `status`: `OK` · `NOT_CONNECTED` (no key configured) · `NO_HISTORY` (a past period without `dashboard-jdbc`) · `ERROR` (the source failed — the response is still `200`). Anything but `OK` has an empty `value` / `series` / `rows` and, mostly, `freshness: null`.
- `freshness.kind`: `LIVE` (`asOf` = when the server computed it) · `CACHED` (`asOf` = when it was fetched from the outside) · `DAILY` (`asOf` = when the daily load ran).
- `rankings` hold the top 10 rows; `group` is `traffic` · `pages` · `geo` · `app` (a card per group, a tab per ranking). `funnel` is `null` when the app has no cohort source; otherwise it has a `status`: `OK` · `TOO_LARGE` (the cohort of the period exceeds 50,000 accounts — `steps` is empty, shorten the period) · `ERROR` (the calculation failed — `steps` is empty). With `OK` the first step is the cohort itself (`rate` 1.0), the other `rate`s are against the cohort size. The funnel is cached for 5 minutes, the other numbers for 75 seconds (`skeleton.dashboard.cache`). `reference` (anonymous visits, not part of the cohort) is `null` when the app has no such metric or it is not `OK`; its `rate` is cohort size / visits.
- `waterfall` (the revenue bridge) is `null` when no module contributes one (`payment-jdbc` does). `status` `ERROR` → `currencies` is empty. One bridge per currency, **never summed**, in the tile order (configured currency first, then by absolute net). `steps` are drawn left to right as given: `kind` `START` (a bar from zero) · `DELTA` (a floating step, negative goes down) · `SUBTOTAL` (a bar from zero, a check point) · `TOTAL` (the last bar, from zero). Step keys from `payment-jdbc`: `gross` · `discount` (only when there were discounts) · `paid` · `refunds` · **`net` = the `payment.net-revenue` tile, always** · `fees` (only when at least one fee line the provider reported falls in the period; a returned fee is positive) · `tax` (only when a provider withheld tax, e.g. a merchant of record) · `payout` = `net` + `fees` + `tax`. Only the `TOTAL` has `parts`, and they add up to it exactly: `settled` (always — the part whose fee is known, minus fees and tax) · `pending` (the fee is not known yet: a provider that reports fees has no fee line for this part — it may never get one, e.g. orders paid before the reconcile was switched on) · `unreported.<provider>` (a provider that never reports fees; `label` is the provider id). Unknown fees are never estimated: draw `pending` / `unreported.*` as their own segments of the last bar. **A part can be negative** (in that period more was handed back than taken in, e.g. a refund of an order paid in an earlier period): draw a negative part below the zero line, never clamp it to zero or drop it. Amounts are in the currency's smallest unit.
- `flow` (the sign-up flow: source → how far each person got) is `null` when there is no funnel or no module splits the cohort into segments (`account-jdbc` does, only with `skeleton.account.signup-source.enabled=true`). It reads the same cohort as the funnel, with the same limit and cache: `status` `OK` · `TOO_LARGE` · `ERROR` (`nodes` and `links` empty). If only the flow fails, `flow` is `ERROR` and the funnel stays `OK`. `columns` is always `["source", "reached"]`. Node ids: `source:<source value>` · `source:(other)` · `source:(unknown)` (no source row — signed up before the switch, no cookie, or no analytics consent) · `reached:<step key>`. Order as given: sources by people, largest first (top 6, ties by name), then `(other)`, then `(unknown)` (each only when present); steps are the cohort (`reached:account.signed-up`, "signed up only") then the funnel steps by `order` — a step that does not give account ids is left out. Each person is in **one** link, to the furthest step they reached, so the links add up to the cohort size (= the first funnel step). Links of 0 are not sent, but **a node's value can be 0**: every step node is sent even when nobody stopped there (a node with no links), so draw it as an empty slot, not an error. `label`s are English source text (`Other`, `Unknown source`, the step labels, the raw source value): the screen localises by `id` and adds the "up to" wording.
- **Targets** (each metric, always present): `canSetTarget` — `true` for a tile whose daily values add up to the period value (`payment.net-revenue` · `payment.paid-count` · `account.signed-up` · `coupon.used` · `cloudflare.visits` · `cloudflare.pageviews`) when a target store (`dashboard-jdbc`) is there; `false` for distinct-people tiles like `auth-session.active`, and for every tile without a store. `target` — `null` unless a target is stored for the tile (§3b), otherwise `{ "perDay": 100, "value": { "amount": 700, "currency": null }, "series": [ { "at": "2026-10-19T15:00:00Z", "value": 100 } ] }`: `value.amount` = `perDay` × days in the period, `series` has one point per bucket of `series` (same `at`) with `perDay` × the days of that bucket (a cut-off last week is shorter), and is `null` for `interval: HOUR` (one day). A money target is in one currency: `target` is `null` when `value[0].currency` (the series currency) differs from it or is unknown.
- **Hourly** (each metric, always present): `hourly` — `true` for a count tile whose events have a time of their own (`account.signed-up` · `payment.paid-count` · `coupon.used`), and `cloudflare.visits` · `cloudflare.pageviews` when the dashboard time zone is a whole number of hours from UTC (not for 30 · 45 minute zones); its weekday × hour heatmap is §3c. Past Cloudflare hours come from the nightly hour rows; a past day without them in the last 7 days (not loaded yet between midnight and the nightly load, or after failed loads) is read live for that whole day. An older day without hour rows makes any `interval: HOUR` read of a range reaching it `NO_HISTORY`: the heatmap is empty, and so are the overview's one-day `series` and, with `compare=true`, `previousSeries` (`[]`). Money tiles are never hourly (refunds would make negative cells).
- `ga.returning` is a **ranking**, not a tile: group `traffic`, columns `["Visitors", "Users"]`, exactly two rows `New` and `Returning` with the user counts (`values: [n]`). The screen computes the share from the two counts. (Five GA rankings in all, as in the key list below.)
- Tile keys: `cloudflare.visits` · `cloudflare.pageviews` · `account.signed-up` · `auth-session.active` · `payment.net-revenue` · `payment.paid-count`. Ranking keys: `cloudflare.{referrers,paths,countries,devices}` · `ga.{channels,campaigns,landing-pages,page-transitions,returning}` · `app.*`.

## 2. One ranking

### GET /api/v1/admin/dashboard/rankings/{key}?from&to&limit=100
`limit` is clamped to 1..500. Response `{ "value": <ranking as above> }`. Unknown key → `404 DASHBOARD.RANKING_NOT_FOUND`.

### GET /api/v1/admin/dashboard/realtime
Needs `dashboard.read`. Provided by `dashboard-ga`; **`404` when the app does not have it — hide the "N online" badge.** Visitors who accepted analytics cookies only (GA), last 30 minutes.

```json
{ "value": { "status": "OK", "freshness": { "kind": "CACHED", "asOf": "2026-10-27T03:00:00Z" },
             "activeUsers": 7,
             "pages":     [ { "label": "Home", "values": [4] } ],
             "countries": [ { "label": "KR",   "values": [5] } ] } }
```
`status` as for the cards (`NOT_CONNECTED` = answer `200` with zeros and empty lists). Cached on the server for 60 seconds per project.

**GA rankings** (`ga.*`) are filled from the daily table only: today is not loaded (GA settles its numbers hours later), so a range ending today shows data up to yesterday; `freshness` is `DAILY` with the time of the last load ("GA as of hh:mm"). `ga.returning` has `columns: ["Visitors", "Users"]` (first column is the row label, like every ranking) and exactly two rows `New` and `Returning` (`values: [users]`); read the rows by name. The users are summed over the days of the range, so someone who came on several days counts several times — treat the share as approximate. With a configured key event the sessions-based rankings get a second column `Conversions` (`columns` then has three entries — label, Sessions, Conversions — and each row's `values` two).

## 3. Screen settings (your own)

### GET /api/v1/admin/dashboard/layout · PUT (same path)
Needs `dashboard.read`. **Your own settings only** — there is no account id in the path, the caller is the signed-in account. Stored by `dashboard-jdbc`; without it both calls are `404 DASHBOARD.LAYOUT_UNAVAILABLE` and the screen keeps its settings in the browser (key by account id).

```json
{ "value": { "hidden": ["cloudflare.pageviews", "funnel"], "order": ["tiles", "chart", "rankings.traffic", "rankings.pages", "rankings.geo", "funnel", "app"] } }
```
- `hidden`: card keys and tile / ranking keys that are switched off. `order`: card keys in display order.
- **Card keys (canonical)**: `tiles` · `chart` · `funnel` · `app` · `returning` (the small new / returning card, drawn only when `ga.returning` exists) · `waterfall` (the revenue bridge, drawn only when `waterfall` is not `null`) · `flow` (the sign-up flow, drawn only when `flow` is not `null`) · `heatmap` (the weekday × hour heatmap, §3c, drawn only when a metric is `hourly`) · `rankings.<group>` for the ranking groups — `rankings.traffic`, `rankings.pages`, `rankings.geo` always, and `rankings.<group>` for any `group` a ranking of this app has in the overview response. The `app` ranking group is drawn as the `app` card. A card key the server does not know is `400`.
- GET before any save answers the empty default `{ "hidden": [], "order": [] }`. PUT replaces everything (body `{ hidden, order }`, missing = empty) and answers what was stored.
- `400 DASHBOARD.LAYOUT_INVALID`: a key the app does not know (not a card key and not a tile / ranking of this app), a duplicate, an `order` entry that is not a card key, too many keys, or more than 4000 characters when stored.

## 3b. Targets (shared by everyone)

One daily target per tile, the same for every operator. Stored by `dashboard-jdbc`; without it all three calls are `404 DASHBOARD.TARGETS_UNAVAILABLE` (the overview still answers, with `target: null` and `canSetTarget: false`). Saving or removing drops the cached overview targets at once on the server that took the call; other servers pick the change up within their cache period (`skeleton.dashboard.cache.db`).

### GET /api/v1/admin/dashboard/targets
Needs `dashboard.read`. Ordered by `metricKey`.
```json
{ "values": [ { "metricKey": "payment.net-revenue", "perDay": 100000, "currency": "KRW", "updatedBy": "acc_1", "updatedAt": "2026-12-29T01:02:03.123456Z" } ] }
```

### PUT /api/v1/admin/dashboard/targets/{metricKey}
Needs `dashboard.manage`. Body `{ "perDay": 100000, "currency": "KRW" }` (`currency` only for a `MONEY` tile, an ISO 4217 code). Creates or replaces; answers the stored line as `{ "value": { metricKey, perDay, currency, updatedBy, updatedAt } }` (`updatedBy` = the caller's account id).
`400 DASHBOARD.TARGET_INVALID`: unknown tile, a tile with `canSetTarget: false`, a money tile without a three-letter upper-case currency, a currency on a non-money tile, `perDay` missing, ≤ 0, or so large that `perDay` × 366 does not fit a 64-bit integer.

### DELETE /api/v1/admin/dashboard/targets/{metricKey}
Needs `dashboard.manage`. `204`, also when there was no target.

## 3c. Weekday × hour heatmap

### GET /api/v1/admin/dashboard/heatmap/{metricKey}?from&to
Needs `dashboard.read`. `from` · `to` as in §1. Only a tile with `hourly: true`, otherwise `404 DASHBOARD.HEATMAP_NOT_FOUND`. Cached like the overview DB numbers.

```json
{ "value": { "metric": "account.signed-up", "zone": "Asia/Seoul", "status": "OK",
  "freshness": { "kind": "LIVE", "asOf": "2026-10-28T05:30:00Z" },
  "totals": [[0, 0, 3, …24 numbers], …7 rows], "hours": [[1, 1, 1, …24 numbers], …7 rows] } }
```

- Row 0 is **Monday** … row 6 Sunday, column = hour 0–23, both in the dashboard time zone (`zone`). `totals[d][h]` = events in that cell over the period; `hours[d][h]` = how many such clock hours the period really had, so the average is `totals / hours` and a cell with `hours` 0 is drawn empty (not 0).
- `hours` follows the calendar: a 10-day range has 48 hours for the weekdays seen twice; on a daylight-saving start the skipped hour has 0, on the end the repeated hour has 2 (and its events add up in one cell).
- The range ends **now**: hours after now are not counted (the running hour counts as one). A range wholly in the future is all zeros with `OK`.
- `status` as in §1; anything but `OK` has both grids all zeros (7 × 24) and `freshness: null`.

## 4. Errors

| `code` | status | when |
|---|---|---|
| `DASHBOARD.RANGE_INVALID` | 400 | the date range cannot be used |
| `DASHBOARD.RANKING_NOT_FOUND` | 404 | no ranking with that key |
| `DASHBOARD.LAYOUT_UNAVAILABLE` | 404 | the app has no server-side screen settings store (no `dashboard-jdbc`) — keep them in the browser |
| `DASHBOARD.LAYOUT_INVALID` | 400 | the screen settings cannot be stored |
| `DASHBOARD.TARGETS_UNAVAILABLE` | 404 | the app has no target store (no `dashboard-jdbc`) |
| `DASHBOARD.TARGET_INVALID` | 400 | the target cannot be stored |
| `DASHBOARD.HEATMAP_NOT_FOUND` | 404 | no tile with that key, or the tile is not `hourly` |
| `COMMON.FORBIDDEN` | 403 | no `dashboard.read` (or `dashboard.manage` to change targets) |

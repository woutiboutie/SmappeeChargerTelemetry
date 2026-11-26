# 0011. REST API conventions

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

The case evaluates *"response shapes, query parameters, and error handling"* and wants the API *"honest about
errors"*. Minimum endpoints: latest reading, revision history of one interval, energy over a range.

## Decision

**Base path** `/api/v1`. Version in the path: explicit, easy to route, easy to curl.

**Resources**

| Method & path | Purpose | ADR |
|---|---|---|
| `POST /chargers/{chargerId}/samples` | Ingest a batch | 0004 |
| `GET  /chargers?limit&after` | List chargers (ordered by id, keyset-paginated: `after` = last id seen) with `ratedPowerW`, `ratedPowerChangedAt`, `firmwareVersion`, `lastPushAt` | 0013 |
| `GET  /chargers/{chargerId}` | One charger | |
| `GET  /chargers/{chargerId}/readings/latest` | Latest reading | 0008 |
| `GET  /chargers/{chargerId}/readings?from&to[&asOf]` | Belief series over a range | 0001 |
| `GET  /chargers/{chargerId}/readings/{intervalStart}[?asOf]` | Belief for one interval ("14:00 today", "as of yesterday") | 0001 |
| `GET  /chargers/{chargerId}/readings/{intervalStart}/history` | Every revision of one interval, oldest first | 0001 |
| `GET  /chargers/{chargerId}/energy?from&to[&asOf]` | Energy consumed | 0007 |
| `GET  /chargers/{chargerId}/ingest-batches?limit` | Recent pushes with created/duplicate/conflict counts, newest first | 0002 |
| `GET  /health` | Liveness + DB check (used by the compose healthcheck) | |

**Query parameters**
- All instants are ISO-8601 **with offset** (ADR 0006). `from` is inclusive, `to` is inclusive (both are
  reading labels). `from`, `to` and `intervalStart` in the path must be on a 5-minute boundary (`400`
  otherwise), and `from ≤ to`.
- **`+` in a query string means a space.** `?asOf=2026-11-26T14:00:00+01:00` typed into curl arrives as
  `…14:00:00 01:00` and fails to parse. Clients must send `%2B01:00` (or use `Z`). The server rejects the
  space form with a `400` whose `detail` says exactly this, rather than guessing. The README's curl
  examples use `Z` or `--data-urlencode`. In the path (`/readings/{intervalStart}`) `+` is literal and works.
- `asOf` defaults to "now" and is echoed back in every bitemporal response, so a result can be re-asked.
  It must not be in the future (`400`): a future `asOf` would return an answer that changes as data arrives.
  Answers for an `asOf` within the last ~10 s can still change (settle window, ADR 0006).
- Range limits: `to − from ≤ 31 days` for `readings` and `energy` (`400` beyond that). Pagination isn't
  needed within that bound (≤ 8 929 rows).
- `history` and `ingest-batches` take `limit` (default 100, max 1000). `history` returns the **most recent**
  `limit` revisions, presented oldest first, plus `totalRevisions` and `truncated`. Taking the *oldest*
  `limit` instead would hide the current belief behind a charger that spammed corrections.
- `chargerId` must match `^[A-Za-z0-9._-]{1,64}$`. Ids are case-sensitive (ADR 0010).

**Response shapes**
- JSON, camelCase, instants in `Z`, energy as integer Wh, temperature as a decimal number.
- Every reading carries `intervalStart`, `recordedAt`, `sourceSequence` and `flags`. The consumer always knows
  both time axes and the data quality.
- Collections are wrapped (`{"chargerId": …, "asOf": …, "items": [...]}`), not bare arrays, so metadata can be
  added without breaking clients. A single reading is wrapped the same way (`{"chargerId": …, "asOf": …,
  "reading": {…}}`), so "no reading" is `"reading": null` in the same shape rather than a different one.
- "Known but no data" → `200` with `null` values and coverage information. "Unknown" → `404`.

**Errors: RFC 9457 `application/problem+json`**, produced by `ExceptionMapper`s in one place:

```json
{
  "type": "https://telemetry.local/problems/invalid-samples",
  "title": "Batch rejected: invalid samples",
  "status": 422,
  "detail": "2 of 48 samples violate hard validation rules; no samples were stored.",
  "instance": "/api/v1/chargers/charger-003/samples",
  "serverTime": "2026-11-26T14:05:01.402Z",
  "errors": [
    { "index": 7,  "field": "energyWh",  "code": "NEGATIVE_ENERGY",  "message": "must be >= 0" },
    { "index": 31, "field": "timestamp", "code": "FUTURE_TIMESTAMP", "message": "more than 300s ahead of server time" }
  ]
}
```

| Status | Meaning |
|---|---|
| 400 | Unusable request: malformed body, bad/missing query parameter, unaligned interval, offset-less time, future `asOf`, range too long, invalid `chargerId` on ingest |
| 404 | Unknown charger (GET endpoints. Ingest registers unknown chargers, ADR 0013) |
| 413 / 415 | Batch too large / wrong content type |
| 422 | Well-formed request, but one or more samples unusable (per-sample `errors[]`, ADR 0004) |
| 500 | Unexpected. Generic `detail`, correlation id, stack trace only in the log |
| 503 | Database unavailable, or another push for the same charger is still running. `Retry-After` set. Tells chargers to retry |

## Consequences

- Clients get one consistent error shape and can switch on `code`.
- The URL structure mirrors the domain (charger → readings → interval → history), so the API is discoverable
  without docs.
- No OpenAPI spec is generated (cut for time). This ADR and the README examples are the contract.

## Alternatives considered

- **Bare arrays for collections.** Smaller, but you can't add `asOf`/coverage metadata later without breaking
  clients.
- **Header-based versioning / content negotiation.** More "pure", harder to use with curl in a debrief.
- **Ad-hoc error bodies.** Problem Details is a standard, and costs nothing extra.

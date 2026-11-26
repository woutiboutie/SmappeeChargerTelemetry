# 0003. Revision precedence: most recently received wins

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

With several revisions for one `(charger, interval)`, we need a deterministic rule for which one is the
belief (ADR 0001).

*Clarifications:*
- Chargers do **not** mark values as provisional or final, and we don't need to model that.
- *"We trust the most recent value the most."* A correction that doesn't fit between its neighbours (the
  register would drop) is still trusted. In practice such corrections are manual, e.g. after replacing the
  meter component.

## Decision

The belief is the revision with the greatest **`recorded_at`** (transaction time). Ties, which only happen
when one batch contains several revisions of the same interval, go to the greater **`source_seq`**.

- "Most recent" means *most recently received by the backend*, not *highest sequence*.
- A revision that conflicts with its neighbours still becomes the belief. It gets a quality flag (ADR 0005),
  and energy derivation handles the discontinuity (ADR 0007).
- If a new revision has a **lower** `source_seq` than the current belief for that interval, it is still stored
  and still wins, but gets the `OUT_OF_ORDER_SEQUENCE` flag so the anomaly is visible.

## Consequences

- One rule (`ORDER BY recorded_at DESC, source_seq DESC`) serves both "now" and "as of T".
- Replays never win by accident: an already-stored key is a `DUPLICATE` and is never inserted (ADR 0002).
  The only way an older value can win is a sample the backend has **never seen** arriving after a newer one.
  A FIFO buffer on the charger makes that unlikely, and the flag makes it visible.
- Works when the charger's sequence counter resets: newer data still wins.
- "Most recently received" is only meaningful if `recorded_at` follows processing order. It is stamped after
  the charger lock is taken, from the database clock, and never goes backwards per charger (ADR 0006). With
  an app-server clock stamped before the lock, two racing pushes (or two backend replicas with clock skew)
  could give the *later-processed* batch the *earlier* timestamp, and the older value would win.

## Alternatives considered

- **Highest `source_seq` wins.** Uses the source's own ordering and is immune to delivery reordering. But
  any counter reset (firmware reset, charger swap) would make every later correction lose to old data, which
  goes against "trust the most recent". Rejected.
- **Provisional/final status field.** Chargers don't send it (clarification). Inventing it would mean
  inventing semantics.

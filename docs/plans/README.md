# How this was built with AI

The case asks to see how AI was used: how the problem was decomposed, what was specified up front and what was
corrected afterwards. This folder records that. Everything below comes from the Claude Code session logs and the
git history of 26 November 2026 (times are local, CET).

| Time | Step | Who did what |
|---|---|---|
| 20 Nov | Clarifying questions | I sent Smappee questions on the open points, each with my proposed answer. Their answers are marked *Clarification* in the ADRs |
| 06:33–06:50 | Design | Claude Code drafted 12 ADRs and the architecture sketch from the case and the answers. I corrected it three times (below) |
| 06:53–07:13 | Adversarial review | A separate session attacked the design before any code existed. Findings folded into the ADRs, logged in [`docs/reviews/`](../reviews/2026-11-26-architecture-review.md). Commit `e2c9e09` |
| 07:16–07:30 | Foundation | [Plan 1: Foundation](01-foundation.md): Maven build plus the frozen `telemetry-api` / `telemetry-spi` contracts |
| 07:30–08:32 | Parts in parallel | [Plan 2: Parts](02-parts.md): core, store, rest, simulator and infra, then an end-to-end integration stage |

## 1. Specify first: ADRs as the spec

The first prompt was the pasted email with Smappee's answers, plus:

> Can you create a list of markdown ADR's + an architecture sketch under /docs for this?

The ADRs became the spec for everything after it. No code was written until they had been reviewed.

### What I corrected in the design

| My prompt | What changed |
|---|---|
| "were there any assumptions made?" | Claude listed every assumption it had made silently, riskiest first: the meaning of `sequence`, when the register is read for label `T`, the payload shape, replay order. The ones that matter are now in [architecture §9](../architecture.md#9-assumptions-and-open-points) and the README's open questions |
| "I would also send information about the charger in every message (like the ratedPower in W for example 11000W) so we can check if the sample is within expected bounds and not sending garbage" | [ADR 0013](../adr/0013-charger-metadata-in-every-push.md). The jump check uses the charger's own rating instead of a seeded table or a 22 kW default, with a sanity range so a lying rating can't switch the check off |
| "the chargers are sharing a buffer in your deployment. I don't think this is a good representation of what would be going on in real life. each charger would have his own persistence locally in case the ingestion endpoint goes down." | One state volume per charger, write-ahead before the first send, crash-safe writes ([ADR 0012](../adr/0012-charger-simulator.md)) |

## 2. Attack the design before building it

> please check out the adr's and architecture created in this repo and attack any issue you can find

This found 16 issues that would have broken in production and 16 wrong claims or contradictions. Examples:
the same sample twice in one batch would fail the batch forever, `recorded_at` from the app clock would let an older
value win, and pairwise energy deltas over-count after a single low reading. All of them are in the
[review log](../reviews/2026-11-26-architecture-review.md) with the fix and the ADR it changed.

## 3. Build: implement → review loops

> I want you to start an implementation, review loop for each part of this application and one for the
> infrastructure. implementation should be done by Haiku, review by Opus. each should use their own worktree. once
> the review is clean. merge it to main with a sensible message + run all tests to see if everything is working.

How the loop is set up. [Plan 1](01-foundation.md) and [Plan 2](02-parts.md) have the full briefs each agent
received, verbatim apart from local paths:

- **Contracts first.** A foundation stage builds the Maven reactor and the complete `telemetry-api` and
  `telemetry-spi`, with javadoc stating the semantics. After that they are frozen. The other parts work only from
  the ADRs and that javadoc, so they can run in parallel without touching each other's code.
- **Ownership.** Each part owns its own module and works in its own git worktree and branch. A real contract gap is
  reported as `CONTRACT ISSUE:` instead of edited around.
- **Cheap model writes, strong model checks.** Haiku implements against the fixed spec. Opus reviews read-only,
  runs `mvn verify` itself, checks that the integration tests actually ran rather than being skipped, and grades
  findings as blocker, major or minor. A part is clean when the build is green with no blocker or major findings.
  The loop is capped at 5–6 rounds.
- **Serialised merges.** Each clean part pulls `main`, runs the full build, then merges with `--no-ff`.
- **End-to-end last.** Once everything is merged, an infra stage runs `docker compose up`, checks every endpoint
  and runs `scripts/smoke.sh`.

| Part | Rounds | What the first review caught |
|---|---|---|
| foundation | 2 | raw ingest input not copied safely |
| store | 2 | `recorded_at` clamp when the database clock steps back |
| rest | 2 | 3 blockers/majors, including resources not wired to the JAX-RS application |
| core | 2 | slowdown from extreme decimal input; temperature range checked after rounding |
| simulator | 2 | a retried batch did not stay byte-identical, which breaks idempotent replay |
| infra (setup) | 3 | 5 blockers/majors in the Felix runtime and compose wiring |
| infra (end-to-end) | 1 | duplicate `javax.ws.rs` / `javax.servlet` bundles made every `/api/v1` route return 404. The Maven build could not catch this; only running the container did |

The `fix(...)` commits in `git log` are those review rounds.

## 4. Left open on purpose

The reviewers rated these minor and they were not fixed:

- `telemetry-rest`: no test checks what is logged for a rejected push. When the body is never read (e.g. a bad
  charger id), the log line shows the size limit instead of a size.
- Simulator: about half of the simulated corrections repeat the same value, and a few create a fake meter reset on
  `charger-002`.
- Nothing in the Maven build guards against the duplicate-bundle 404 coming back. Only the compose smoke test does.

## 5. What I would do differently

- Commit each plan before running it, and the first design draft before the review, so the diff shows the
  corrections. Here the design and the review fixes landed in one commit, and these plans were written up afterwards
  from the session logs.
- Add a test that starts the Felix runtime in the build (bnd testing or Pax Exam), so runtime wiring bugs fail
  `mvn verify` instead of only the smoke test.

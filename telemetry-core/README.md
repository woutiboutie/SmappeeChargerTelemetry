# telemetry-core

Private bundle (package `telemetry.core`) with the ingest, read and energy services. No exports.

## Configuration: PID `telemetry.validation`

Read by `IngestServiceImpl` through `@Designate`; changes apply to the next push without a restart.
A configuration that fails validation is logged and ignored, and the previous settings stay in force.

| Key | Type | Default | Meaning |
| --- | --- | --- | --- |
| `futureToleranceSeconds` | long | `300` | Timestamps further ahead of server time are rejected (`FUTURE_TIMESTAMP`). |
| `maxSampleAge` | ISO-8601 duration string | `P90D` | Timestamps older than this before server time are rejected (`TIMESTAMP_TOO_OLD`). Parsed with `Duration.parse`. |
| `driftFlagSeconds` | long | `30` | A timestamp snapped to the 5-minute grid by more than this gets `CLOCK_DRIFT`. |
| `temperatureMinC` | double | `-40.0` | Lower bound of the operating range; outside it the sample gets `TEMPERATURE_OUT_OF_RANGE`. |
| `temperatureMaxC` | double | `90.0` | Upper bound of the operating range. Must not be below `temperatureMinC`. |
| `ratedPowerMinW` | int | `1000` | Smallest rated power accepted as valid (ADR 0013). |
| `ratedPowerMaxW` | int | `350000` | Largest rated power accepted as valid (ADR 0013). Must not be below `ratedPowerMinW`. |
| `maxBatchSize` | int | `500` | A push with more samples is rejected with `BatchTooLargeException` (413). Must be at least 1. |

The physical temperature limits (-273.15 to 1000 C, Tier 1) are fixed and not configurable.

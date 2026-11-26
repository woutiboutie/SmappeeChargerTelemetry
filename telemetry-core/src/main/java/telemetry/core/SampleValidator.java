package telemetry.core;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import telemetry.api.Intervals;
import telemetry.api.Sample;
import telemetry.api.SampleError;
import telemetry.api.ValidationCode;

/**
 * Tier-1 validation of raw samples (ADR 0004, 0005) and snapping of timestamps to the 5-minute grid (ADR 0006).
 *
 * <p>Every problem of every sample is collected; nothing is thrown. A {@code null} JSON value counts as absent.
 * A sample is accepted only when it produces no error, so the returned samples line up with the request order
 * exactly when there are no errors.
 */
final class SampleValidator {

    /** Half an interval: timestamps at or after the midpoint round up (half-up, ADR 0006). */
    private static final long HALF_INTERVAL_SECONDS = Intervals.LENGTH.getSeconds() / 2;
    private static final long INTERVAL_SECONDS = Intervals.LENGTH.getSeconds();

    private SampleValidator() {
    }

    /** Outcome of validating one request: the accepted samples, or the errors that reject the batch. */
    record ValidationResult(List<Sample> samples, List<SampleError> errors) {
    }

    static ValidationResult validate(List<?> raw, Instant serverTime, ValidationSettings settings) {
        List<Sample> samples = new ArrayList<>(raw.size());
        List<SampleError> errors = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            if (!(raw.get(i) instanceof Map<?, ?> fields)) {
                errors.add(new SampleError(i, null, ValidationCode.INVALID_TYPE, "sample must be a JSON object"));
                continue;
            }
            List<SampleError> local = new ArrayList<>();
            Sample sample = validateOne(i, fields, serverTime, settings, local);
            if (local.isEmpty()) {
                samples.add(sample);
            } else {
                errors.addAll(local);
            }
        }
        return new ValidationResult(samples, errors);
    }

    /** Rounds a timestamp half-up to the nearest 5-minute boundary (ADR 0006). Sub-second parts are dropped. */
    static Instant snap(Instant reported) {
        long bucket = Math.floorDiv(reported.getEpochSecond() + HALF_INTERVAL_SECONDS, INTERVAL_SECONDS);
        return Instant.ofEpochSecond(bucket * INTERVAL_SECONDS);
    }

    private static Sample validateOne(int index, Map<?, ?> fields, Instant serverTime,
                                      ValidationSettings settings, List<SampleError> errors) {
        Instant timestamp = validateTimestamp(index, fields.get("timestamp"), errors);
        if (timestamp != null) {
            if (timestamp.isAfter(serverTime.plus(settings.futureTolerance()))) {
                errors.add(error(index, "timestamp", ValidationCode.FUTURE_TIMESTAMP,
                        "more than " + settings.futureTolerance().getSeconds() + "s ahead of server time"));
            } else if (timestamp.isBefore(serverTime.minus(settings.maxSampleAge()))) {
                errors.add(error(index, "timestamp", ValidationCode.TIMESTAMP_TOO_OLD,
                        "older than " + settings.maxSampleAge().toDays() + " days"));
            }
        }

        Long sequence = validateSequence(index, fields.get("sequence"), errors);

        Object rawEnergy = fields.get("energyWh");
        Long energy = null;
        if (rawEnergy != null) {
            energy = toInteger(rawEnergy);
            if (energy == null) {
                errors.add(error(index, "energyWh", ValidationCode.INVALID_TYPE,
                        "energyWh must be an integer that fits a signed 64-bit value"));
            } else if (energy < 0) {
                errors.add(error(index, "energyWh", ValidationCode.NEGATIVE_ENERGY, "must be >= 0"));
            }
        }

        Object rawTemperature = fields.get("temperatureC");
        BigDecimal temperature = null;
        if (rawTemperature != null) {
            temperature = toTemperature(rawTemperature);
            if (temperature == null) {
                errors.add(error(index, "temperatureC", ValidationCode.INVALID_TYPE, "temperatureC must be a number"));
            } else if (temperature.compareTo(ValidationSettings.PHYSICAL_TEMPERATURE_MIN) < 0
                    || temperature.compareTo(ValidationSettings.PHYSICAL_TEMPERATURE_MAX) > 0) {
                errors.add(error(index, "temperatureC", ValidationCode.TEMPERATURE_NOT_PHYSICAL,
                        "outside -273.15 .. 1000 C"));
            }
        }

        if (rawEnergy == null && rawTemperature == null) {
            errors.add(error(index, null, ValidationCode.NO_MEASUREMENT,
                    "energyWh and temperatureC are both absent"));
        }

        if (!errors.isEmpty() || timestamp == null || sequence == null) {
            return null;
        }
        return new Sample(timestamp, snap(timestamp), sequence, energy, temperature);
    }

    private static Instant validateTimestamp(int index, Object raw, List<SampleError> errors) {
        if (raw == null) {
            errors.add(error(index, "timestamp", ValidationCode.MISSING_FIELD, "timestamp is required"));
            return null;
        }
        if (raw instanceof String text) {
            try {
                return OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
            } catch (RuntimeException e) {
                // fall through to the type error below
            }
        }
        errors.add(error(index, "timestamp", ValidationCode.INVALID_TYPE,
                "timestamp must be ISO-8601 with an explicit offset"));
        return null;
    }

    private static Long validateSequence(int index, Object raw, List<SampleError> errors) {
        if (raw == null) {
            errors.add(error(index, "sequence", ValidationCode.MISSING_FIELD, "sequence is required"));
            return null;
        }
        Long value = toInteger(raw);
        if (value == null) {
            errors.add(error(index, "sequence", ValidationCode.INVALID_TYPE,
                    "sequence must be an integer that fits a signed 64-bit value"));
            return null;
        }
        if (value < 0) {
            errors.add(error(index, "sequence", ValidationCode.NEGATIVE_SEQUENCE, "must be >= 0"));
        }
        return value;
    }

    private static SampleError error(int index, String field, ValidationCode code, String message) {
        return new SampleError(index, field, code, message);
    }

    /**
     * An integral JSON value as a {@code long}, or null when the value is not an integer or does not fit. A
     * decimal with a fraction is not an integer, even when it is {@code 1.0}-like with a non-zero fraction.
     */
    static Long toInteger(Object value) {
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue();
        }
        if (value instanceof BigInteger big) {
            return big.bitLength() < 64 ? big.longValue() : null;
        }
        if (value instanceof BigDecimal decimal) {
            if (decimal.signum() != 0 && decimal.stripTrailingZeros().scale() > 0) {
                return null;
            }
            try {
                return decimal.longValueExact();
            } catch (ArithmeticException e) {
                return null;
            }
        }
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isFinite(d) && d == Math.rint(d) && Math.abs(d) < 0x1p63) {
                return (long) d;
            }
        }
        return null;
    }

    /** A JSON number as a temperature with scale 2, half-up (ADR 0002), or null when it is not a finite number. */
    static BigDecimal toTemperature(Object value) {
        BigDecimal decimal;
        if (value instanceof BigDecimal bd) {
            decimal = bd;
        } else if (value instanceof BigInteger bi) {
            decimal = new BigDecimal(bi);
        } else if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (!Double.isFinite(d)) {
                return null;
            }
            decimal = BigDecimal.valueOf(d);
        } else if (value instanceof Number number) {
            try {
                decimal = new BigDecimal(number.toString());
            } catch (NumberFormatException e) {
                return null;
            }
        } else {
            return null;
        }
        return decimal.setScale(2, RoundingMode.HALF_UP);
    }
}

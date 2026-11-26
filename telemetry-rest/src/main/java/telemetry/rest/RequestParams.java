package telemetry.rest;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.Instant;
import java.util.regex.Pattern;

/**
 * Parsing and validation of path and query parameters (ADR 0006, 0011). Range checks that belong to the
 * domain (5-minute alignment, future {@code asOf}, 31-day ranges, {@code from <= to}) are left to the api
 * services, which throw {@code InvalidRequestException} for them.
 */
final class RequestParams {

    /** Charger id pattern (ADR 0011). Ids are case-sensitive (ADR 0010). */
    static final Pattern CHARGER_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    static final int DEFAULT_LIMIT = 100;
    static final int MAX_LIMIT = 1000;

    private RequestParams() {
    }

    static boolean isValidChargerId(String chargerId) {
        return chargerId != null && CHARGER_ID.matcher(chargerId).matches();
    }

    /** Reads never reveal whether a malformed id exists, so a malformed id is simply unknown: {@code 404}. */
    static void requireReadableChargerId(String chargerId) {
        if (!isValidChargerId(chargerId)) {
            throw new ProblemException(404, ProblemType.UNKNOWN_CHARGER, "unknown charger");
        }
    }

    /** A required query parameter instant: missing or blank is {@code 400}. */
    static Instant requiredInstant(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ProblemException(400, ProblemType.INVALID_REQUEST,
                    "query parameter '" + name + "' is required");
        }
        return parseInstant(name, raw, false);
    }

    /** A required path segment instant ({@code intervalStart}): '+' is literal in a path, so no space hint. */
    static Instant requiredPathInstant(String name, String raw) {
        return parseInstant(name, raw, true);
    }

    /** An optional instant: missing or blank yields {@code null} ("now", decided by the service). */
    static Instant optionalInstant(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return parseInstant(name, raw, false);
    }

    /**
     * Parses an ISO-8601 instant with an explicit offset or {@code Z} (ADR 0006). In a query string a {@code +}
     * arrives as a space; when the value only parses after turning that space back into {@code +}, the request is
     * rejected with an explanation instead of guessing (ADR 0011). Path segments keep {@code +} literal, so the
     * hint is only given for query parameters.
     */
    private static Instant parseInstant(String name, String raw, boolean pathSegment) {
        try {
            return OffsetDateTime.parse(raw, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
        } catch (DateTimeParseException e) {
            if (!pathSegment && raw.indexOf(' ') >= 0 && parses(raw.replace(' ', '+'))) {
                throw new ProblemException(400, ProblemType.INVALID_REQUEST,
                        "query parameter '" + name + "' has a space where the offset's '+' belongs: in a query "
                                + "string '+' means a space. Send %2B instead of + (for example "
                                + "2026-11-26T14:00:00%2B01:00), or use Z.");
            }
            String where = pathSegment ? "path segment '" + name + "'" : "query parameter '" + name + "'";
            throw new ProblemException(400, ProblemType.INVALID_REQUEST,
                    where + " must be an ISO-8601 instant with an offset, for example "
                            + "2026-11-26T14:00:00Z or 2026-11-26T15:00:00+01:00");
        }
    }

    /** Public entry for query parameters, kept for callers that pass a bare name. */
    static Instant parseInstant(String name, String raw) {
        return parseInstant(name, raw, false);
    }

    /** The {@code limit} parameter: an integer from 1 to 1000, default 100. */
    static int limit(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_LIMIT;
        }
        int value;
        try {
            value = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidLimit();
        }
        if (value < 1 || value > MAX_LIMIT) {
            throw invalidLimit();
        }
        return value;
    }

    /** Cursor for keyset pagination: blank means the first page. */
    static String cursor(String raw) {
        return raw == null || raw.isBlank() ? null : raw;
    }

    private static ProblemException invalidLimit() {
        return new ProblemException(400, ProblemType.INVALID_REQUEST,
                "query parameter 'limit' must be an integer from 1 to " + MAX_LIMIT);
    }

    private static boolean parses(String value) {
        try {
            OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }
}

package telemetry.core;

/**
 * The effective rating of one push (ADR 0013). A reported, valid rating is used and registered; a missing or invalid
 * one falls back to the last valid registered rating and flags the batch.
 */
final class RatedPowerResolver {

    private RatedPowerResolver() {
    }

    /**
     * @param effectiveW rating used for this push's samples, or null when nothing valid is known
     * @param registerUpdateW new registered rating to store, or null to keep the registered one
     * @param invalid true when the reported rating was missing or invalid (flag RATED_POWER_INVALID)
     * @param changed true when a registered rating was replaced by a different one (flag RATED_POWER_CHANGED)
     */
    record RatingDecision(Integer effectiveW, Integer registerUpdateW, boolean invalid, boolean changed) {
    }

    /**
     * @param reportedW the valid reported rating (already range-checked), or null
     * @param registeredW the last valid registered rating, or null
     */
    static RatingDecision decide(Integer reportedW, Integer registeredW) {
        if (reportedW == null) {
            return new RatingDecision(registeredW, null, true, false);
        }
        if (registeredW == null) {
            // the first known rating is not a change (ADR 0013)
            return new RatingDecision(reportedW, reportedW, false, false);
        }
        if (reportedW.equals(registeredW)) {
            return new RatingDecision(reportedW, null, false, false);
        }
        return new RatingDecision(reportedW, reportedW, false, true);
    }
}

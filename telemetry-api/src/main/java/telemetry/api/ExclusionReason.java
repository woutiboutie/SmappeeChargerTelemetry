package telemetry.api;

/** Why a reading was left out of an energy total (ADR 0007). */
public enum ExclusionReason {
    /** Single reading far above its neighbours that returns to the baseline next. */
    SPIKE,
    /** Single reading far below its neighbours that returns to the baseline next. */
    DIP,
    /** Increase larger than the rated power allows, without a return to the baseline. */
    JUMP
}

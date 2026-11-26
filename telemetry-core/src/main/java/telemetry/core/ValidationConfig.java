package telemetry.core;

import org.osgi.service.metatype.annotations.AttributeDefinition;
import org.osgi.service.metatype.annotations.ObjectClassDefinition;

/** Configuration of the {@code telemetry.validation} PID: thresholds and the batch size limit (ADR 0004, 0005, 0013). */
@ObjectClassDefinition(id = "telemetry.validation", name = "Telemetry validation",
        description = "Thresholds of sample validation and plausibility checks, the rated-power range and the batch size.")
public @interface ValidationConfig {

    @AttributeDefinition(name = "Future tolerance (s)",
            description = "Timestamps further ahead of server time are rejected (FUTURE_TIMESTAMP).")
    long futureToleranceSeconds() default 300L;

    @AttributeDefinition(name = "Maximum sample age",
            description = "ISO-8601 duration. Timestamps older than this are rejected (TIMESTAMP_TOO_OLD).")
    String maxSampleAge() default "P90D";

    @AttributeDefinition(name = "Drift flag threshold (s)",
            description = "A timestamp snapped to the 5-minute grid by more than this is flagged CLOCK_DRIFT.")
    long driftFlagSeconds() default 30L;

    @AttributeDefinition(name = "Temperature minimum (C)",
            description = "Lower bound of the operating range; outside it the sample is flagged.")
    double temperatureMinC() default -40.0;

    @AttributeDefinition(name = "Temperature maximum (C)",
            description = "Upper bound of the operating range; outside it the sample is flagged.")
    double temperatureMaxC() default 90.0;

    @AttributeDefinition(name = "Rated power minimum (W)",
            description = "Smallest rated power accepted as valid (ADR 0013).")
    int ratedPowerMinW() default 1000;

    @AttributeDefinition(name = "Rated power maximum (W)",
            description = "Largest rated power accepted as valid (ADR 0013).")
    int ratedPowerMaxW() default 350000;

    @AttributeDefinition(name = "Maximum samples per batch",
            description = "A push with more samples is rejected with 413 (ADR 0004).")
    int maxBatchSize() default 500;
}

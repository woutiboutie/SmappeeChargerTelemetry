package telemetry.api;

/**
 * Accepts one push from one charger: a batch lands fully or not at all (ADR 0004).
 *
 * <p>Implementations throw {@link InvalidRequestException}, {@link InvalidSamplesException},
 * {@link BatchTooLargeException} or {@link TelemetryUnavailableException}. Successful calls return only after
 * the batch has committed.
 */
public interface IngestService {

    /**
     * Validates, classifies and stores one push.
     *
     * @param request the raw push, not yet validated
     * @return the committed batch and per-sample outcomes
     * @throws InvalidRequestException the request as a whole is unusable
     * @throws InvalidSamplesException one or more samples violate hard rules; nothing was stored
     * @throws BatchTooLargeException the batch exceeds the configured maximum sample count
     * @throws TelemetryUnavailableException storage is unavailable or the charger is busy
     */
    IngestResult ingest(IngestRequest request);
}

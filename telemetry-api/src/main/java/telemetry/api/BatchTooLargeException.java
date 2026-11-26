package telemetry.api;

/** The batch has more samples than the configured maximum: {@code 413}. Nothing was stored. */
public class BatchTooLargeException extends TelemetryException {

    private static final long serialVersionUID = 1L;

    private final int sampleCount;
    private final int maxBatchSize;

    public BatchTooLargeException(int sampleCount, int maxBatchSize) {
        super("batch has " + sampleCount + " samples, the maximum is " + maxBatchSize);
        this.sampleCount = sampleCount;
        this.maxBatchSize = maxBatchSize;
    }

    public int getSampleCount() {
        return sampleCount;
    }

    public int getMaxBatchSize() {
        return maxBatchSize;
    }
}

package telemetry.api;

/** A read refers to a charger that has never pushed: {@code 404}. */
public class UnknownChargerException extends TelemetryException {

    private static final long serialVersionUID = 1L;

    private final String chargerId;

    public UnknownChargerException(String chargerId) {
        super("unknown charger: " + chargerId);
        this.chargerId = chargerId;
    }

    public String getChargerId() {
        return chargerId;
    }
}

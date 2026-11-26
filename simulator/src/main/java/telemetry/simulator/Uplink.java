package telemetry.simulator;

/** One POST of a push body to the ingest endpoint. Injectable so the simulator can be tested without a network. */
interface Uplink {

    Result post(String body);

    /**
     * The HTTP status, the response body, and an error for transport failures (timeouts, refused connections),
     * which carry status {@link #TRANSPORT}.
     */
    record Result(int status, String body, String error) {

        static final int TRANSPORT = -1;

        static Result transportFailure(String error) {
            return new Result(TRANSPORT, null, error);
        }

        boolean transportFailed() {
            return status == TRANSPORT;
        }
    }
}

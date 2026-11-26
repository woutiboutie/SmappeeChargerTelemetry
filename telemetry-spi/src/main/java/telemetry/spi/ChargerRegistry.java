package telemetry.spi;

import java.util.List;
import java.util.Optional;
import telemetry.api.ChargerInfo;

/**
 * Read access to the charger rows (ADR 0009, 0013). Registration itself happens inside
 * {@link SampleStore#inChargerTransaction} on the first accepted push, so there is no create method here.
 *
 * <p>Like {@link SampleStore}, implementations throw {@link telemetry.api.TelemetryUnavailableException} when the
 * database cannot be reached or a lock wait times out. They never leak {@code SQLException} or other runtime
 * exceptions, because those would surface as a 500 instead of a 503 (ADR 0011).
 *
 * <p>An unknown charger is an empty result, not an error; the core maps it to 404.
 */
public interface ChargerRegistry {

    /** The charger with this id (case-sensitive), or empty if it has never pushed. */
    Optional<ChargerInfo> find(String chargerId);

    /**
     * Chargers ordered by id ascending (binary collation), keyset-paginated: returns at most {@code limit} chargers
     * whose id is strictly greater than {@code afterId}. A null {@code afterId} starts at the beginning. Empty if
     * there are none. {@code limit} is at least 1.
     */
    List<ChargerInfo> list(String afterId, int limit);
}

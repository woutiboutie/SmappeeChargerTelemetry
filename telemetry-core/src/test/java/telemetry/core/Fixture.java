package telemetry.core;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import telemetry.api.IngestRequest;
import telemetry.api.IngestResult;
import telemetry.api.IngestService;
import telemetry.api.ReadingQueryService;
import telemetry.api.EnergyService;

/** Shared setup: an in-memory store, a database clock and a server clock that tests move per push. */
final class Fixture {

    static final String DAY1 = "2026-11-26";
    static final String DAY2 = "2026-11-27";

    final AtomicReference<Instant> databaseNow = new AtomicReference<>(Instant.parse("2026-11-26T12:00:00Z"));
    final InMemoryStore store = new InMemoryStore(databaseNow::get);
    Instant serverNow = Instant.parse("2026-11-26T12:00:00Z");

    /** Moves both the server clock and the database clock, as one push at that moment would see them. */
    void at(String isoInstant) {
        serverNow = Instant.parse(isoInstant);
        databaseNow.set(serverNow);
    }

    IngestService ingest() {
        return ingest(ValidationSettings.defaults());
    }

    IngestService ingest(ValidationSettings settings) {
        return new IngestServiceImpl(store, Clock.fixed(serverNow, ZoneOffset.UTC), settings);
    }

    IngestResult push(String chargerId, Integer ratedW, Map<String, Object>... samples) {
        return push(ingest(), chargerId, ratedW, List.of(samples));
    }

    IngestResult push(IngestService service, String chargerId, Integer ratedW, List<Map<String, Object>> samples) {
        Map<String, Object> charger = new LinkedHashMap<>();
        charger.put("ratedPowerW", ratedW);
        charger.put("firmwareVersion", "2.4.1");
        return service.ingest(new IngestRequest(chargerId, charger, List.copyOf(samples)));
    }

    ReadingQueryService queries() {
        return new ReadingQueryServiceImpl(store, store, Clock.fixed(serverNow, ZoneOffset.UTC));
    }

    EnergyService energy() {
        return new EnergyServiceImpl(store, store, Clock.fixed(serverNow, ZoneOffset.UTC));
    }

    /** A raw sample as the REST adapter hands it over: null values stand for absent keys. */
    static Map<String, Object> sample(String timestamp, long sequence, Object energyWh, Object temperatureC) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("timestamp", timestamp);
        map.put("sequence", sequence);
        map.put("energyWh", energyWh);
        map.put("temperatureC", temperatureC);
        return map;
    }

    /** A sample with a normal temperature, so no informational flag interferes. */
    static Map<String, Object> sample(String timestamp, long sequence, long energyWh) {
        return sample(timestamp, sequence, energyWh, 31.5);
    }

    static String at(String day, String hms) {
        return day + "T" + hms + "Z";
    }
}

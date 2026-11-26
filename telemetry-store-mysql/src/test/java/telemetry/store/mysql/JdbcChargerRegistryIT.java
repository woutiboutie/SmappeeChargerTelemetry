package telemetry.store.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import telemetry.api.ChargerInfo;
import telemetry.api.IngestCounts;
import telemetry.spi.ChargerUpdate;

/** Charger rows: lookup, case-sensitive ids and keyset pagination against MySQL 8.4. */
class JdbcChargerRegistryIT {

    private static JdbcSampleStore store;
    private static JdbcChargerRegistry registry;

    @BeforeAll
    static void setUp() {
        store = new JdbcSampleStore();
        MysqlContainerSupport.injectDataSource(store, MysqlContainerSupport.dataSource());
        registry = new JdbcChargerRegistry();
        MysqlContainerSupport.injectDataSource(registry, MysqlContainerSupport.dataSource());
    }

    @Test
    void unknownChargerIsEmptyNotAnError() {
        assertThat(registry.find(MysqlContainerSupport.newChargerId("nobody"))).isEmpty();
    }

    @Test
    void chargerIdsAreCaseSensitive() {
        String base = MysqlContainerSupport.newChargerId("Case");
        String lower = base.toLowerCase(java.util.Locale.ROOT);
        String upper = base.toUpperCase(java.util.Locale.ROOT);
        register(base, 11_000);
        register(lower, 22_000);

        assertThat(registry.find(base)).hasValueSatisfying(info -> assertThat(info.ratedPowerW()).isEqualTo(11_000));
        assertThat(registry.find(lower)).hasValueSatisfying(info -> assertThat(info.ratedPowerW()).isEqualTo(22_000));
        assertThat(registry.find(base).orElseThrow().id()).isEqualTo(base);
        if (!upper.equals(base)) {
            assertThat(registry.find(upper)).isEmpty();
        }
    }

    @Test
    void listIsKeysetPaginatedInBinaryIdOrder() {
        String prefix = MysqlContainerSupport.newChargerId("page");
        List<String> ids = new ArrayList<>();
        for (String suffix : new String[] {"a", "b", "c", "d", "e"}) {
            ids.add(prefix + "-" + suffix);
            register(prefix + "-" + suffix, 7_000);
        }

        // Walk the whole table in pages of 3; every page is ordered, no page exceeds the limit, and the walk
        // sees each of our chargers exactly once, in order.
        List<String> walked = new ArrayList<>();
        String after = null;
        while (true) {
            List<ChargerInfo> page = registry.list(after, 3);
            assertThat(page.size()).isLessThanOrEqualTo(3);
            if (page.isEmpty()) {
                break;
            }
            for (int i = 1; i < page.size(); i++) {
                assertThat(page.get(i).id()).isGreaterThan(page.get(i - 1).id());
            }
            if (after != null) {
                assertThat(page.get(0).id()).isGreaterThan(after);
            }
            for (ChargerInfo info : page) {
                if (info.id().startsWith(prefix)) {
                    walked.add(info.id());
                }
            }
            after = page.get(page.size() - 1).id();
        }
        assertThat(walked).containsExactlyElementsOf(ids);
    }

    @Test
    void listStartsAfterTheGivenIdAndRespectsTheLimit() {
        String prefix = MysqlContainerSupport.newChargerId("after");
        register(prefix + "-1", 1_000);
        register(prefix + "-2", 1_000);
        register(prefix + "-3", 1_000);

        List<ChargerInfo> firstTwo = registry.list(prefix + "-0", 2);
        assertThat(firstTwo).extracting(ChargerInfo::id).containsExactly(prefix + "-1", prefix + "-2");
        assertThat(registry.list(prefix + "-2", 1)).extracting(ChargerInfo::id).containsExactly(prefix + "-3");
        assertThatThrownBy(() -> registry.list(null, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reportsRatingFirmwareAndLastPushOfRegisteredCharger() {
        String id = MysqlContainerSupport.newChargerId("info");
        register(id, 11_000);
        store.inChargerTransaction(id, tx -> {
            tx.updateCharger(new ChargerUpdate(9_000, tx.snapshot().recordedAt(), "fw-9.9", null, null));
            return null;
        });

        assertThat(registry.find(id)).hasValueSatisfying(info -> {
            assertThat(info.ratedPowerW()).isEqualTo(9_000);
            assertThat(info.ratedPowerChangedAt()).isNotNull();
            assertThat(info.firmwareVersion()).isEqualTo("fw-9.9");
            assertThat(info.lastPushAt()).isNotNull();
        });
    }

    /** One push that only registers the charger with a rating, so the row exists with the given rating. */
    private static void register(String id, int ratedPowerW) {
        store.inChargerTransaction(id, tx -> {
            tx.insertBatch(new IngestCounts(0, 0, 0, 0, 0));
            tx.updateCharger(new ChargerUpdate(ratedPowerW, null, null, null, null));
            return null;
        });
    }
}

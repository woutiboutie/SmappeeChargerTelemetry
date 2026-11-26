package telemetry.core;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import telemetry.api.Coverage;
import telemetry.api.EnergyReport;
import telemetry.api.EnergyService;
import telemetry.api.Intervals;
import telemetry.api.Reading;
import telemetry.api.ReadingPoint;
import telemetry.core.EnergyCalculator.EnergyComputation;
import telemetry.api.UnknownChargerException;
import telemetry.spi.ChargerRegistry;
import telemetry.spi.SampleStore;

/** Energy consumed over a range, derived from the belief series (ADR 0007). */
@Component(service = EnergyService.class)
public class EnergyServiceImpl implements EnergyService {

    @Reference
    private SampleStore store;

    @Reference
    private ChargerRegistry registry;

    private Clock clock = Clock.systemUTC();

    public EnergyServiceImpl() {
        // required by Declarative Services
    }

    EnergyServiceImpl(SampleStore store, ChargerRegistry registry, Clock clock) {
        this.store = store;
        this.registry = registry;
        this.clock = clock;
    }

    @Override
    public EnergyReport energy(String chargerId, Instant from, Instant to, Instant asOf) {
        QueryRules.chargerId(chargerId);
        QueryRules.aligned(from, "from");
        QueryRules.aligned(to, "to");
        QueryRules.range(from, to);
        Instant effective = QueryRules.asOf(asOf, clock.instant());
        registry.find(chargerId).orElseThrow(() -> new UnknownChargerException(chargerId));

        List<Reading> withEnergy = store.beliefSeries(chargerId, from, to, effective).stream()
                .filter(reading -> reading.energyWh() != null)
                .toList();

        int expected = (int) ((to.getEpochSecond() - from.getEpochSecond()) / Intervals.LENGTH.getSeconds() + 1);
        int present = Math.min(withEnergy.size(), expected);
        Coverage coverage = new Coverage(expected, present, expected - present);

        EnergyComputation computation = EnergyCalculator.compute(withEnergy);
        boolean hasTwo = withEnergy.size() >= 2;
        ReadingPoint first = hasTwo ? point(withEnergy.get(0)) : null;
        ReadingPoint last = hasTwo ? point(withEnergy.get(withEnergy.size() - 1)) : null;
        boolean complete = !withEnergy.isEmpty()
                && withEnergy.get(0).intervalStart().equals(from)
                && withEnergy.get(withEnergy.size() - 1).intervalStart().equals(to);

        return new EnergyReport(chargerId, from, to, effective, computation.energyWh(), complete, first, last,
                coverage, computation.resets(), computation.excluded());
    }

    private static ReadingPoint point(Reading reading) {
        return new ReadingPoint(reading.intervalStart(), reading.energyWh());
    }
}

package telemetry.spi;

/**
 * Work performed inside one per-charger transaction (ADR 0009, 0010).
 *
 * <p><b>Must be re-runnable.</b> On a deadlock the store rolls back and runs the work again, up to three attempts in
 * total. Each attempt gets a new {@link ChargerTransaction} with a fresh snapshot and a fresh {@code recordedAt}.
 * The work must therefore keep no state between attempts and perform no side effects outside the transaction
 * (no logging of results, no metrics, no network calls). Logging happens after {@code inChargerTransaction}
 * returns.
 *
 * <p>Any exception thrown by the work rolls the transaction back and propagates unchanged.
 *
 * @param <T> the result type
 */
@FunctionalInterface
public interface ChargerUnitOfWork<T> {

    /**
     * Runs the work against the locked charger.
     *
     * @param tx the transaction handle, valid only for the duration of this call
     * @return the result, returned to the caller of {@link SampleStore#inChargerTransaction}
     */
    T execute(ChargerTransaction tx);
}

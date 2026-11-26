package telemetry.api;

import java.util.List;

/**
 * One keyset page of chargers, ordered by id (ADR 0011).
 *
 * @param items chargers on this page
 * @param nextAfter value to pass as {@code after} for the next page, or {@code null} on the last page
 */
public record ChargerPage(List<ChargerInfo> items, String nextAfter) {

    public ChargerPage {
        items = Check.copy(items, "items");
    }
}

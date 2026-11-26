package telemetry.core;

import java.util.Map;
import telemetry.api.ChargerMetadata;

/**
 * Lenient parsing of the {@code charger} object of a push (ADR 0013). Bad values become absent, never a rejection.
 */
final class ChargerMetadataParser {

    private ChargerMetadataParser() {
    }

    /**
     * @param charger the raw {@code charger} object, or null when it was absent or not an object
     * @param settings supplies the valid rated-power range
     */
    static ChargerMetadata parse(Map<String, Object> charger, ValidationSettings settings) {
        if (charger == null) {
            return new ChargerMetadata(null, null);
        }
        return new ChargerMetadata(ratedPower(charger.get("ratedPowerW"), settings),
                firmware(charger.get("firmwareVersion")));
    }

    private static Integer ratedPower(Object raw, ValidationSettings settings) {
        Long value = SampleValidator.toInteger(raw);
        if (value == null || value < settings.ratedPowerMinW() || value > settings.ratedPowerMaxW()) {
            return null;
        }
        return value.intValue();
    }

    private static String firmware(Object raw) {
        if (raw instanceof String text && !text.isBlank() && text.length() <= ChargerMetadata.FIRMWARE_MAX_LENGTH) {
            return text;
        }
        return null;
    }
}

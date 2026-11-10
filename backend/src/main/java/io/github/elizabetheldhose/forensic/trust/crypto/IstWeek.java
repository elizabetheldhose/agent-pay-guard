package io.github.elizabetheldhose.forensic.trust.crypto;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;

/**
 * Weekly budget periods: calendar weeks from Monday 00:00 to Sunday 23:59:59.999 in
 * Asia/Kolkata. A period is named by its Monday. India has no daylight saving, so every period is
 * exactly 7 x 24 hours, but the zone rules are used anyway rather than a fixed offset.
 */
public final class IstWeek {
    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private IstWeek() {
    }

    public static LocalDate periodStart(Instant instant) {
        return instant.atZone(IST).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }
}

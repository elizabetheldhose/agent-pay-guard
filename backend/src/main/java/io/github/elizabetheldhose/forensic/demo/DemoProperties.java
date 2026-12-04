package io.github.elizabetheldhose.forensic.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * The hosted demo ({@code demo} profile). Everything here is inert unless {@code enabled} is true, which only
 * {@code application-demo.properties} sets.
 *
 * @param enabled          the demo profile is active
 * @param perIpHourly      "Try the demo" accounts one client IP may create per hour (refused tries count)
 * @param perIpDaily       the same per 24 hours
 * @param globalDaily      accounts the whole demo may create per calendar day (Asia/Kolkata)
 * @param userTtl          a demo user is deleted this long after it was created
 * @param cleanupInterval  pause between cleanup runs
 * @param cleanupEnabled   tests switch the background run off and call the job directly
 * @param cleanupBatch     most users one run deletes
 * @param seedTimeout      how long "Try the demo" waits for the seeded past order to be paid
 * @param proxySecret      shared with the Next.js proxy (LIMELY_PROXY_SECRET); the client IP header is trusted only
 *                         on a request that carries it. Blank = no header is ever trusted
 * @param videoUrl         link to the demo video shown in the assistant; blank hides the link
 */
@ConfigurationProperties("limely.demo")
public record DemoProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("3") int perIpHourly,
        @DefaultValue("5") int perIpDaily,
        @DefaultValue("300") int globalDaily,
        @DefaultValue("PT24H") Duration userTtl,
        @DefaultValue("PT10M") Duration cleanupInterval,
        @DefaultValue("true") boolean cleanupEnabled,
        @DefaultValue("20") int cleanupBatch,
        @DefaultValue("PT10S") Duration seedTimeout,
        @DefaultValue("") String proxySecret,
        @DefaultValue("") String videoUrl
) {
    @Override
    public String toString() {
        return "DemoProperties[enabled=" + enabled + ", perIpHourly=" + perIpHourly + ", perIpDaily=" + perIpDaily
                + ", globalDaily=" + globalDaily + ", userTtl=" + userTtl + "]";
    }
}

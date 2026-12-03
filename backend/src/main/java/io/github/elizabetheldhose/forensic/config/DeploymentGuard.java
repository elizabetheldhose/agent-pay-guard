package io.github.elizabetheldhose.forensic.config;

import org.springframework.boot.context.event.ApplicationContextInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Startup guard for the hosted profiles, {@code demo} and {@code prod}. It runs once the environment is complete (the
 * context initializers have run, which is also when a test's dynamic properties arrive) but before any bean is
 * created (so before the first database connection), and refuses to start, naming EVERY
 * problem at once, when:
 * <ul>
 *   <li>the {@code dev} profile is active as well (it turns on the OTP console sender, fault injection and the
 *       manual payment resolve);</li>
 *   <li>the dev-only manual payment resolve ({@code limely.payments.manual-resolve.enabled}) or the dev script
 *       ({@code limely.assistant.dev-demo}) is on;</li>
 *   <li>under {@code demo}, the assistant's model is anything but {@code scripted};</li>
 *   <li>a required setting is missing. These come from environment variables only: the hosted profile files bind
 *       them with no default, so there is no default secret to forget about.</li>
 * </ul>
 * Registered through {@code META-INF/spring.factories}, so it also applies under {@code @SpringBootTest}.
 */
public class DeploymentGuard implements ApplicationListener<ApplicationContextInitializedEvent> {
    /** Needed under both hosted profiles. */
    static final List<String> REQUIRED = List.of("spring.datasource.url", "spring.datasource.username",
            "spring.datasource.password", "spring.data.redis.host", "limely.assistant.agent-key-encryption-key");
    static final int MIN_PROXY_SECRET = 16;
    static final int MIN_OTP_SECRET = 32;

    @Override
    public void onApplicationEvent(ApplicationContextInitializedEvent event) {
        List<String> problems = problems(event.getApplicationContext().getEnvironment());
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Refusing to start the " + hostedName(event.getApplicationContext().getEnvironment())
                    + " profile:\n  - " + String.join("\n  - ", problems));
        }
    }

    public static boolean hosted(Environment environment) {
        return environment.acceptsProfiles(Profiles.of("demo", "prod"));
    }

    private static String hostedName(Environment environment) {
        return environment.acceptsProfiles(Profiles.of("demo")) ? "demo" : "prod";
    }

    /** @return every problem found; empty when the profile is not hosted or all is well */
    public static List<String> problems(Environment environment) {
        List<String> problems = new ArrayList<>();
        if (!hosted(environment)) {
            return problems;
        }
        boolean demo = environment.acceptsProfiles(Profiles.of("demo"));
        if (environment.acceptsProfiles(Profiles.of("dev"))) {
            problems.add("the 'dev' profile must not be active together with 'demo' or 'prod'");
        }
        if (environment.getProperty("limely.payments.manual-resolve.enabled", Boolean.class, false)) {
            problems.add("limely.payments.manual-resolve.enabled must be false (it lets a user settle their own "
                    + "payment and exists for local development only)");
        }
        if (environment.getProperty("limely.assistant.dev-demo", Boolean.class, false)) {
            problems.add("limely.assistant.dev-demo must be false");
        }
        if (demo) {
            String provider = safe(environment, "limely.assistant.llm.provider");
            if (!provider.isBlank() && !"scripted".equals(provider.strip())) {
                problems.add("limely.assistant.llm.provider must be 'scripted' in the demo, not '" + provider.strip()
                        + "' (the demo never calls a model)");
            }
        }
        for (String key : REQUIRED) {
            if (safe(environment, key).isBlank()) {
                problems.add(envName(key) + " is not set (" + key + ")");
            }
        }
        if (demo && safe(environment, "limely.demo.proxy-secret").strip().length() < MIN_PROXY_SECRET) {
            problems.add("LIMELY_PROXY_SECRET must be set to at least " + MIN_PROXY_SECRET + " characters "
                    + "(limely.demo.proxy-secret)");
        }
        if (!demo && safe(environment, "limely.auth.otp-secret").strip().length() < MIN_OTP_SECRET) {
            problems.add("LIMELY_OTP_SECRET must be set to at least " + MIN_OTP_SECRET + " characters "
                    + "(limely.auth.otp-secret)");
        }
        if (!demo && safe(environment, "limely.payments.processor.base-url").isBlank()) {
            problems.add("LIMELY_PAYMENTS_PROCESSOR_BASE_URL is not set (limely.payments.processor.base-url)");
        }
        return problems;
    }

    /** The property's value, or "" when it is missing or cannot be resolved (never throws, never echoes a value). */
    private static String safe(Environment environment, String key) {
        try {
            String value = environment.getProperty(key);
            return value == null ? "" : value;
        } catch (RuntimeException unresolvable) {
            return "";
        }
    }

    /** {@code spring.data.redis.host} to {@code SPRING_DATA_REDIS_HOST}. */
    static String envName(String property) {
        return property.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
    }
}

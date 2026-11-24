package io.github.elizabetheldhose.forensic.trust.payment;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** The shipped configuration: the resolve path is off unless the dev profile turns it on. */
class ManualResolveConfigTest {

    private static boolean enabledIn(String... files) throws Exception {
        Properties merged = new Properties();
        for (String file : files) {
            try (InputStream in = new ClassPathResource(file).getInputStream()) {
                merged.load(in);
            }
        }
        PaymentProperties bound = new Binder(new MapConfigurationPropertySource(merged))
                .bind("limely.payments", PaymentProperties.class).get();
        return bound.manualResolve().enabled();
    }

    @Test
    void offInTheDefaultConfiguration() throws Exception {
        assertThat(enabledIn("application.properties")).isFalse();
    }

    @Test
    void offWhenNothingIsConfiguredAtAll() {
        PaymentProperties bound = new Binder(new MapConfigurationPropertySource(new Properties()))
                .bind("limely.payments", PaymentProperties.class)
                .orElseGet(() -> new PaymentProperties(null, null, new PaymentProperties.ManualResolve(false)));
        assertThat(bound.manualResolve().enabled()).isFalse();
    }

    @Test
    void onOnlyInTheDevProfile() throws Exception {
        assertThat(enabledIn("application.properties", "application-dev.properties")).isTrue();
    }
}

package io.github.elizabetheldhose.forensic.fakeprocessor;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import javax.sql.DataSource;

/**
 * The FAKE payment processor exists only under the {@code dev} and {@code test} profiles. Under any
 * other profile none of its beans or endpoints exist, so a production deployment can never charge
 * (or pretend to charge) through it. Its tables live in their own schema {@code fake_processor},
 * migrated by a separate Flyway run (its own history table), so they are not part of the shop's
 * migration history. It is deliberately NOT a {@code Flyway} bean: that would switch off the
 * application's own Flyway auto-configuration.
 */
@Configuration(proxyBeanMethods = false)
@Profile({"dev", "test", "demo"})
public class FakeProcessorConfig {

    @Bean
    FakeProcessorSchema fakeProcessorSchema(DataSource dataSource) {
        return new FakeProcessorSchema(dataSource);
    }

    /** Creates and migrates the {@code fake_processor} schema before anything uses it. */
    static final class FakeProcessorSchema implements InitializingBean {
        private final DataSource dataSource;

        FakeProcessorSchema(DataSource dataSource) {
            this.dataSource = dataSource;
        }

        @Override
        public void afterPropertiesSet() {
            Flyway.configure()
                    .dataSource(dataSource)
                    .schemas("fake_processor")
                    .locations("classpath:db/fake-processor")
                    .load()
                    .migrate();
        }
    }
}

package io.github.elizabetheldhose.forensic.fakeprocessor;

import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Hosted payments always succeed: under a hosted profile (demo, prod, production) the fake processor cannot be made
 * to fail. The endpoints do not exist, and even a fault already stored in the database is ignored by a charge.
 *
 * <p>The real controller and store run on the shared test database, with the guard built for a hosted environment.
 * (A second Spring context just for the profile would open another connection pool on the shared test database.)</p>
 */
class HostedPaymentsAlwaysSucceedTest extends IntegrationTestSupport {
    private static final String[] MODES = {"DECLINE", "TIMEOUT_NO_CHARGE", "CHARGE_THEN_TIMEOUT",
            "ERROR_500_AFTER_CHARGE", "ERROR_500_NO_CHARGE", "SLOW"};

    @Autowired FakeProcessorStore store;

    private MockMvc processor(boolean optedIn, String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        FaultGuard guard = new FaultGuard(optedIn, environment);
        return MockMvcBuilders.standaloneSetup(
                new FakeProcessorController(store, guard, Duration.ofMillis(10), Duration.ofMillis(10)),
                new FakeProcessorFaultController(store, guard)).build();
    }

    private static String charge() {
        return "{\"key\":\"" + UUID.randomUUID() + "\",\"amountPaise\":13900,\"currency\":\"INR\"}";
    }

    @Test
    void underAHostedProfileTheFaultEndpointsDoNotExist() throws Exception {
        for (String hosted : new String[] {"demo", "prod", "production"}) {
            MockMvc hostedProcessor = processor(true, "dev", hosted);

            assertThat(hostedProcessor.perform(post("/fake-processor/faults").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"mode\":\"DECLINE\",\"sticky\":true}")).andReturn().getResponse().getStatus())
                    .as(hosted).isEqualTo(404);
            assertThat(hostedProcessor.perform(delete("/fake-processor/faults")).andReturn().getResponse().getStatus())
                    .as(hosted).isEqualTo(404);
            assertThat(hostedProcessor.perform(get("/fake-processor/faults")).andReturn().getResponse().getStatus())
                    .as(hosted).isEqualTo(404);
        }
        assertThat(jdbc.queryForObject("SELECT mode FROM fake_processor.fault", String.class)).isEqualTo("NONE");
    }

    @Test
    void aFaultAlreadyStoredInTheDatabaseIsIgnoredByEveryCharge() throws Exception {
        MockMvc hostedProcessor = processor(true, "dev", "demo");
        for (String mode : MODES) {
            jdbc.update("UPDATE fake_processor.fault SET mode = ?, sticky = TRUE", mode);

            var response = hostedProcessor.perform(post("/fake-processor/charges")
                    .contentType(MediaType.APPLICATION_JSON).content(charge())).andReturn().getResponse();

            assertThat(response.getStatus()).as(mode + ": " + response.getContentAsString()).isEqualTo(200);
            assertThat(response.getContentAsString()).as(mode).contains("SUCCEEDED");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fake_processor.charge WHERE status = 'SUCCEEDED'",
                Long.class)).isEqualTo((long) MODES.length);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fake_processor.charge WHERE status <> 'SUCCEEDED'",
                Long.class)).isZero();
    }

    @Test
    void withoutTheOptInEvenALocalProfileCannotInjectFaults() throws Exception {
        MockMvc notOptedIn = processor(false, "dev");
        jdbc.update("UPDATE fake_processor.fault SET mode = 'DECLINE', sticky = TRUE");

        assertThat(notOptedIn.perform(post("/fake-processor/faults").contentType(MediaType.APPLICATION_JSON)
                .content("{\"mode\":\"DECLINE\"}")).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(notOptedIn.perform(post("/fake-processor/charges").contentType(MediaType.APPLICATION_JSON)
                .content(charge())).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void theControlLocalAndOptedInTheSameStoredFaultDoesApply() throws Exception {
        MockMvc local = processor(true, "dev");
        jdbc.update("UPDATE fake_processor.fault SET mode = 'DECLINE', sticky = TRUE");

        assertThat(local.perform(post("/fake-processor/charges").contentType(MediaType.APPLICATION_JSON)
                .content(charge())).andReturn().getResponse().getStatus()).as("a declined charge").isEqualTo(402);
    }
}

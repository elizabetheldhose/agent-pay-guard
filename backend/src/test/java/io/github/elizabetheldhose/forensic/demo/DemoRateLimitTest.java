package io.github.elizabetheldhose.forensic.demo;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;

/** Per-IP and global caps on "Try the demo". */
class DemoRateLimitTest extends DemoTestSupport {

    @Test
    void anIpIsLimitedPerHourAndOthersAreNotAffected() throws Exception {
        String ip = "203.0.113.7";
        for (int i = 0; i < 3; i++) {
            assertThat(startDemo(ip).getResponse().getStatus()).isEqualTo(201);
        }
        MvcResult refused = startDemo(ip);

        assertThat(refused.getResponse().getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(refused.getResponse().getHeader("Retry-After"))).isBetween(1L, 3600L);
        assertThat(json(refused).get("code").asText()).isEqualTo("demo_rate_limited");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class)).as("no user for a refusal")
                .isEqualTo(3);
        assertThat(startDemo("203.0.113.8").getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void anIpIsAlsoLimitedPerDay() throws Exception {
        String ip = "203.0.113.9";
        for (int i = 0; i < 5; i++) {
            if (i == 3) {
                // The hourly window passes; the daily one does not.
                redis.delete(redis.keys("demo:ip:h:*"));
            }
            assertThat(startDemo(ip).getResponse().getStatus()).isEqualTo(201);
        }
        redis.delete(redis.keys("demo:ip:h:*"));

        MvcResult refused = startDemo(ip);

        assertThat(refused.getResponse().getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(refused.getResponse().getHeader("Retry-After"))).isGreaterThan(3600L);
    }

    @Test
    void theForwardedIpIsBelievedOnlyWithTheProxySecret() throws Exception {
        // Without the secret every request is the TCP peer (127.0.0.1 in MockMvc), whatever the header says.
        for (int i = 0; i < 3; i++) {
            MvcResult result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .post("/api/demo/start").header(ClientIpResolver.IP_HEADER, "192.0.2." + (10 + i))).andReturn();
            assertThat(result.getResponse().getStatus()).isEqualTo(201);
        }
        MvcResult fourth = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/demo/start").header(ClientIpResolver.IP_HEADER, "192.0.2.99")).andReturn();
        assertThat(fourth.getResponse().getStatus()).isEqualTo(429);

        // A wrong secret is no better.
        MvcResult wrong = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/demo/start").header(ClientIpResolver.SECRET_HEADER, "not-the-secret")
                .header(ClientIpResolver.IP_HEADER, "192.0.2.98")).andReturn();
        assertThat(wrong.getResponse().getStatus()).isEqualTo(429);

        // The right secret names a different visitor.
        assertThat(startDemo("192.0.2.97").getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void theGlobalDailyCapStopsNewAccounts() throws Exception {
        jdbc.update("INSERT INTO app_user (phone_e164, name, is_demo, created_at) "
                + "SELECT NULL, 'Demo shopper', TRUE, now() FROM generate_series(1, 300)");

        MvcResult refused = startDemo(nextIp());

        assertThat(refused.getResponse().getStatus()).isEqualTo(503);
        assertThat(json(refused).get("code").asText()).isEqualTo("demo_daily_cap");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class)).isEqualTo(300);
    }

    @Test
    void yesterdaysAccountsDoNotCountAgainstToday() throws Exception {
        jdbc.update("INSERT INTO app_user (phone_e164, name, is_demo, created_at) "
                + "SELECT NULL, 'Demo shopper', TRUE, now() - interval '2 days' FROM generate_series(1, 300)");

        assertThat(startDemo(nextIp()).getResponse().getStatus()).isEqualTo(201);
    }
}

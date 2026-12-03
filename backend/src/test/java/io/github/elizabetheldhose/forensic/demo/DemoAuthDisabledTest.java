package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.auth.otp.OtpService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Under the demo profile there is no phone sign-in at all, and the app starts without an OTP secret. */
class DemoAuthDisabledTest extends DemoTestSupport {
    @Autowired ApplicationContext context;

    @Test
    void theOtpEndpointsAreNotFound() throws Exception {
        MvcResult request = mockMvc.perform(post("/api/auth/otp/request").contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"9845122107\"}")).andReturn();
        MvcResult verify = mockMvc.perform(post("/api/auth/otp/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"9845122107\",\"code\":\"123456\"}")).andReturn();

        assertThat(request.getResponse().getStatus()).isEqualTo(404);
        assertThat(verify.getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void noOtpBeansAreLoadedSoNoOtpSecretIsNeeded() {
        assertThat(context.getBeanNamesForType(OtpService.class)).isEmpty();
        assertThat(context.getEnvironment().getProperty("limely.auth.otp-secret", "")).isEmpty();
        assertThat(context.getBeanNamesForType(io.github.elizabetheldhose.forensic.auth.config.AuthProperties.class))
                .isEmpty();
    }

    @Test
    void logoutStillWorksAndTheDemoConfigIsPublic() throws Exception {
        String token = startDemoToken();

        assertThat(mockMvc.perform(post("/api/auth/logout").cookie(cookie(token))).andReturn().getResponse()
                .getStatus()).isEqualTo(204);
        assertThat(getJson("/api/demo/config", null).get("demo").asBoolean()).isTrue();
    }
}

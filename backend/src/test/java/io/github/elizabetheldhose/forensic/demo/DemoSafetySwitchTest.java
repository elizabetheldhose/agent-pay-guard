package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.ScriptedLlmClient;
import io.github.elizabetheldhose.forensic.support.MutableManualResolveSwitch;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The dev-only switches are off in the demo, and cannot be turned on from outside. */
class DemoSafetySwitchTest extends DemoTestSupport {
    @Autowired ApplicationContext context;
    @Autowired MutableManualResolveSwitch manualResolve;

    private static final String CHARGE = "{\"key\":\"%s\",\"amountPaise\":1000,\"currency\":\"INR\"}";

    @Test
    void theManualResolveEndpointIsNotFoundEvenIfTheSwitchObjectSaysOn() throws Exception {
        String token = startDemoToken();
        manualResolve.enable();
        try {
            int status = mockMvc.perform(post("/api/trust/payments/" + UUID.randomUUID() + "/resolve").cookie(cookie(token))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"SUCCEEDED\"}"))
                    .andReturn().getResponse().getStatus();
            assertThat(status).isEqualTo(404);
        } finally {
            manualResolve.reset();
        }
    }

    @Test
    void faultInjectionDoesNotExist() throws Exception {
        assertThat(context.getBeanNamesForType(Object.class)).noneMatch(name -> name.equalsIgnoreCase("fakeProcessorFaultController"));
        // Nothing is mapped there: a GET is a plain 404, and a POST or DELETE is refused too (this test sends an Origin
        // header, so Spring may answer "Invalid CORS request" 403 for a path nothing handles).
        assertThat(mockMvc.perform(get("/fake-processor/faults")).andReturn().getResponse().getStatus()).isEqualTo(404);
        for (var request : new org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder[] {
                post("/fake-processor/faults").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"ERROR_500_NO_CHARGE\",\"sticky\":true}"),
                delete("/fake-processor/faults")}) {
            assertThat(mockMvc.perform(request).andReturn().getResponse().getStatus()).isIn(403, 404, 405);
        }
        assertThat(jdbc.queryForObject("SELECT mode FROM fake_processor.fault", String.class)).isEqualTo("NONE");
    }

    @Test
    void aFaultThatSomehowIsStoredIsIgnoredByTheDemoProcessor() throws Exception {
        jdbc.update("UPDATE fake_processor.fault SET mode = 'ERROR_500_NO_CHARGE', sticky = TRUE");
        try {
            var result = mockMvc.perform(post("/fake-processor/charges").contentType(MediaType.APPLICATION_JSON)
                    .content(CHARGE.formatted(UUID.randomUUID()))).andReturn();
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
        } finally {
            jdbc.update("UPDATE fake_processor.fault SET mode = 'NONE', sticky = FALSE");
        }
    }

    @Test
    void theFakeProcessorAnswersOnlyToLoopbackAndNoForwardedHeaderChangesThat() throws Exception {
        String body = CHARGE.formatted(UUID.randomUUID());

        assertThat(mockMvc.perform(post("/fake-processor/charges").contentType(MediaType.APPLICATION_JSON).content(body)
                .with(request -> {
                    request.setRemoteAddr("203.0.113.5");
                    return request;
                })).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mockMvc.perform(post("/fake-processor/charges").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Forwarded-For", "127.0.0.1").header("X-Real-IP", "127.0.0.1")
                .with(request -> {
                    request.setRemoteAddr("203.0.113.5");
                    return request;
                })).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mockMvc.perform(get("/fake-processor/charges").with(request -> {
            request.setRemoteAddr("198.51.100.20");
            return request;
        })).andReturn().getResponse().getStatus()).isEqualTo(404);
        // From this machine it works (this is how the payment executor reaches it).
        assertThat(mockMvc.perform(post("/fake-processor/charges").contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void theAssistantsModelIsTheScriptedOneAndNoOtherClientExists() {
        assertThat(context.getBeansOfType(LlmClient.class)).hasSize(1).containsValue(context.getBean(ScriptedLlmClient.class));
        assertThat(context.getEnvironment().getProperty("limely.assistant.llm.provider")).isEqualTo("scripted");
    }

    @Test
    void theDevScriptEndpointAndFreeTextTasksAreRefused() throws Exception {
        String token = startDemoToken();

        var devDemo = mockMvc.perform(post("/api/assistant/tasks/dev-demo").cookie(cookie(token))).andReturn();
        var freeText = mockMvc.perform(post("/api/assistant/tasks").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"Buy me anything you like\"}")).andReturn();

        assertThat(devDemo.getResponse().getStatus()).isEqualTo(404);
        assertThat(freeText.getResponse().getStatus()).isEqualTo(403);
        assertThat(json(freeText).get("code").asText()).isEqualTo("demo_free_text_disabled");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_task", Long.class)).isZero();
    }
}

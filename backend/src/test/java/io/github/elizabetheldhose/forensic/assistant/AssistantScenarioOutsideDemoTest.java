package io.github.elizabetheldhose.forensic.assistant;

import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Outside the demo profile the prepared scenarios do not exist, and free text works as it always did. */
class AssistantScenarioOutsideDemoTest extends IntegrationTestSupport {

    @Test
    void theScenarioEndpointsAreNotFound() throws Exception {
        String token = signInToken("+919845122107", null);

        int start = mockMvc.perform(post("/api/assistant/tasks/scenario").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content("{\"scenarioId\":\"restock-usual\"}"))
                .andReturn().getResponse().getStatus();
        int list = mockMvc.perform(get("/api/assistant/scenarios").cookie(cookie(token))).andReturn().getResponse().getStatus();

        assertThat(start).isEqualTo(404);
        assertThat(list).isEqualTo(404);
    }

    @Test
    void theDemoConfigSaysThisIsNotTheDemo() throws Exception {
        String body = mockMvc.perform(get("/api/demo/config")).andReturn().getResponse().getContentAsString();

        assertThat(objectMapper.readTree(body).get("demo").asBoolean()).isFalse();
        assertThat(objectMapper.readTree(body).get("videoUrl").isNull()).isTrue();
    }
}

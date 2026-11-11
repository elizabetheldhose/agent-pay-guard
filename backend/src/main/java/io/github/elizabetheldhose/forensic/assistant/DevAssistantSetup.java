package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.llm.Script;
import io.github.elizabetheldhose.forensic.assistant.llm.ScriptedLlmClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Dev profile only. With no real model yet, any message typed into the assistant replays the
 * demo script. The demo's "poisoned" listing and every other catalog row come from seed/products.json.
 */
@Component
@Profile("dev")
@Order(Ordered.LOWEST_PRECEDENCE)
public class DevAssistantSetup implements ApplicationRunner {
    private final ObjectProvider<ScriptedLlmClient> scripted;
    private final ObjectMapper json;

    public DevAssistantSetup(ObjectProvider<ScriptedLlmClient> scripted, ObjectMapper json) {
        this.scripted = scripted;
        this.json = json;
    }

    @Override
    public void run(ApplicationArguments args) {
        ScriptedLlmClient client = scripted.getIfAvailable();
        if (client != null) {
            client.setFallback(() -> Script.load(json, "demo"));
        }
    }
}

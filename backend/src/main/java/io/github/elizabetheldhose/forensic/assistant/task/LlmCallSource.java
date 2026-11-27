package io.github.elizabetheldhose.forensic.assistant.task;

import org.springframework.stereotype.Component;

/**
 * Who a task's model calls are made for, as stored in {@code assistant_llm_call.source}. The application is always
 * APP, which counts toward the daily budget. Only the evaluation runner (test code) replaces this bean, with EVAL.
 * There is deliberately no configuration property, so no deployment setting can take calls out of the budget.
 */
@Component
public class LlmCallSource {
    public String current() {
        return AssistantRepository.SOURCE_APP;
    }
}

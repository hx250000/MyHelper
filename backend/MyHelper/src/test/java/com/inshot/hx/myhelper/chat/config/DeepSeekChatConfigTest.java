package com.inshot.hx.myhelper.chat.config;

import com.openai.core.JsonValue;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DeepSeekChatConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OpenAiChatAutoConfiguration.class))
            .withUserConfiguration(DeepSeekChatConfig.class)
            .withBean(ToolCallingManager.class, () -> mock(ToolCallingManager.class))
            .withPropertyValues("spring.ai.openai.api-key=test-key", "spring.ai.openai.chat.model=deepseek-v4-pro");

    @Test
    void disablesThinkingInDefaultAndTitleRequestsAndKeepsOtherExtraFields() {
        runner.withPropertyValues(
                "spring.ai.openai.base-url=https://api.deepseek.com/v1",
                "spring.ai.openai.chat.extra-body.thinking.type=enabled",
                "spring.ai.openai.chat.extra-body.custom-field=kept")
                .run(context -> {
                    var model = context.getBean(OpenAiChatModel.class);
                    var chat = request(model, new Prompt("test question"));
                    var title = request(model, new Prompt("test title", model.getOptions().mutate().maxTokens(256).build()));

                    var disabled = JsonValue.from(Map.of("type", "disabled"));
                    assertThat(chat._additionalBodyProperties()).containsEntry("thinking", disabled)
                            .containsEntry("custom-field", JsonValue.from("kept"));
                    assertThat(title._additionalBodyProperties()).containsEntry("thinking", disabled);
                    assertThat(title.maxTokens()).contains(256L);
                });
    }

    @Test
    void respectsTheChatSpecificEndpointAndDoesNotSendDeepSeekOptionsToOtherProviders() {
        runner.withPropertyValues(
                "spring.ai.openai.base-url=https://api.deepseek.com/v1",
                "spring.ai.openai.chat.base-url=https://generativelanguage.googleapis.com/v1beta/openai/")
                .run(context -> {
                    var model = context.getBean(OpenAiChatModel.class);
                    assertThat(request(model, new Prompt("test question"))._additionalBodyProperties())
                            .doesNotContainKey("thinking");
                });
    }

    private static ChatCompletionCreateParams request(OpenAiChatModel model, Prompt prompt) {
        // 检查 SDK 请求体，不访问真实上游。
        Prompt effectivePrompt = ReflectionTestUtils.invokeMethod(model, "buildRequestPrompt", prompt);
        return ReflectionTestUtils.invokeMethod(model, "createRequest", effectivePrompt, false);
    }
}

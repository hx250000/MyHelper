package com.inshot.hx.myhelper.chat.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiChatAutoConfiguration;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class VertexAiConfigTest {

    private ApplicationContextRunner runner() throws IOException {
        // 使用项目的 YAML 默认值，不导入开发机的 .env，也不调用真实模型。
        var yaml = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        return new ApplicationContextRunner()
                .withInitializer(context -> yaml.forEach(context.getEnvironment().getPropertySources()::addLast))
                .withConfiguration(AutoConfigurations.of(GoogleGenAiChatAutoConfiguration.class))
                .withUserConfiguration(VertexAiConfig.class)
                .withBean(ToolCallingManager.class, () -> mock(ToolCallingManager.class))
                .withPropertyValues("AI_CHAT_PROVIDER=google-genai", "GEMINI_API_KEY=test-key",
                        "GEMINI_AI_MODEL=gemini-3.8-flash");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void omitsThinkingConfigForChatAndTitleWhenUnsetOrBlank(String level) throws IOException {
        var runner = runner();
        if (level != null) runner = runner.withPropertyValues("AI_THINKING_LEVEL=" + level);
        runner.run(context -> {
            var model = context.getBean(GoogleGenAiChatModel.class);
            var chat = request(model, new Prompt("test question"));
            var title = request(model, new Prompt("test title", model.getOptions().mutate().maxTokens(256).build()));

            assertThat(chat.modelName()).isEqualTo("gemini-3.8-flash");
            assertThat(chat.config().thinkingConfig()).isEmpty();
            assertThat(title.config().thinkingConfig()).isEmpty();
            assertThat(title.config().maxOutputTokens()).contains(256);
        });
    }

    @Test
    void preservesExplicitThinkingLevel() throws IOException {
        runner().withPropertyValues("AI_THINKING_LEVEL=LOW").run(context -> {
            var model = context.getBean(GoogleGenAiChatModel.class);
            var chat = request(model, new Prompt("test question"));
            assertThat(chat.config().thinkingConfig().orElseThrow().thinkingLevel().orElseThrow().toString())
                    .isEqualTo("LOW");
        });
    }

    private static GoogleGenAiChatModel.GeminiRequest request(GoogleGenAiChatModel model, Prompt prompt) {
        Prompt effective = ReflectionTestUtils.invokeMethod(model, "buildRequestPrompt", prompt);
        return ReflectionTestUtils.invokeMethod(model, "createGeminiRequest", effective);
    }
}

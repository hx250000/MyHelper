package com.inshot.hx.myhelper.chat.config;

import com.google.genai.Client;
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiConnectionProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
        name = "spring.ai.model.chat",
        havingValue = "google-genai"
)
class VertexAiConfig {

    @Bean
    Client googleGenAiClient(GoogleGenAiConnectionProperties properties) {
        String apiKey = properties.getApiKey();
        Assert.hasText(apiKey, "GEMINI_API_KEY is required for Vertex AI Express Mode");
        // Spring AI 2.0.0 ignores the API key in its default Vertex AI client.
        return Client.builder().vertexAI(true).apiKey(apiKey).build();
    }
}

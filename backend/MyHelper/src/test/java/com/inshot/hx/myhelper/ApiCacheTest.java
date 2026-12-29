package com.inshot.hx.myhelper;

import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

@Slf4j
@SpringBootTest
public class ApiCacheTest {
    String systemPrompt = """
            你是一个专业的 Java 开发助手。
            请准确、简洁地回答问题。
            熟悉 Java、Spring Boot 和数据库。
            """;

    @Autowired
    private ChatClient.Builder chatClientBuilder;

    @Test
    public void test() throws InterruptedException {
        var chatClient = chatClientBuilder.build();
        String question = "请解释 Spring Bean 的生命周期。";

        Prompt prompt = new Prompt(List.of(
                new SystemMessage(systemPrompt),
                new UserMessage(question)
        ));
        for (int i = 0; i < 5; i++) {
            long start = System.currentTimeMillis();

            try {
                log.info("第 {} 次请求开始", i + 1);

                var res = chatClient.prompt(prompt).call().chatResponse();

                log.info("第 {} 次请求成功，耗时 {} ms",
                        i + 1,
                        System.currentTimeMillis() - start);

                log.info("Response: {}", res);

            } catch (Exception e) {
                log.error("第 {} 次请求失败，耗时 {} ms",
                        i + 1,
                        System.currentTimeMillis() - start,
                        e);
            }

            Thread.sleep(5000);
        }
    }
}

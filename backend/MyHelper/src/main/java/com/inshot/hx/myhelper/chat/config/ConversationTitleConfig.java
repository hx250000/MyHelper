package com.inshot.hx.myhelper.chat.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

@Configuration(proxyBeanMethods = false)
public class ConversationTitleConfig {

    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor conversationTitleExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("conversation-title-");
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(16);
        // 队列满时放弃标题，绝不回退到正文请求线程执行。
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        return executor;
    }
}

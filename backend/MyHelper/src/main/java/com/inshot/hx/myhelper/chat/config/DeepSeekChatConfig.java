package com.inshot.hx.myhelper.chat.config;

import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

@Configuration(proxyBeanMethods = false)
class DeepSeekChatConfig {

    @Bean
    static BeanPostProcessor deepSeekChatOptions(Environment environment) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                // 属性绑定完成后、共享聊天模型创建前，设置请求默认值。
                if (bean instanceof OpenAiChatProperties properties) {
                    String baseUrl = properties.getBaseUrl();
                    if (!StringUtils.hasText(baseUrl)) {
                        baseUrl = environment.getProperty("spring.ai.openai.base-url");
                    }
                    if (StringUtils.hasText(baseUrl)
                            && "api.deepseek.com".equalsIgnoreCase(URI.create(baseUrl).getHost())) {
                        var extraBody = new HashMap<String, Object>();
                        if (properties.getExtraBody() != null) {
                            extraBody.putAll(properties.getExtraBody());
                        }
                        extraBody.put("thinking", Map.of("type", "disabled"));
                        properties.setExtraBody(extraBody);
                    }
                }
                return bean;
            }
        };
    }
}

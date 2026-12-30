package com.inshot.hx.myhelper.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class SessionAuthConfig implements WebMvcConfigurer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new SessionAuthInterceptor())
                .addPathPatterns(
                        "/api/conversation/**",
                        "/api/messages/**",
                        "/api/chat/**",
                        "/api/files/**",
                        "/api/knowledge/my/**",
                        "/api/knowledge/search/my",
                        "/api/knowledge/search/global"
                )
                .excludePathPatterns(
                        "/api/files/test/upload",
                        "/api/files/test/{fileId}/download"
                );
    }
}

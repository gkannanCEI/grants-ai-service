package com.example.agent.config;

import java.time.Duration;

import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

/** RestTemplates for the funding-round AI providers. */
@Configuration
public class AiHttpConfig {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /** Read timeout stays under the 60 s the Angular caller waits. */
    @Bean
    public RestTemplate geminiRestTemplate(RestTemplateBuilder builder) {
        return builder.setConnectTimeout(CONNECT_TIMEOUT)
                .setReadTimeout(Duration.ofSeconds(45))
                .build();
    }

    /** A local llama3 can be slow. */
    @Bean
    public RestTemplate ollamaRestTemplate(RestTemplateBuilder builder) {
        return builder.setConnectTimeout(CONNECT_TIMEOUT)
                .setReadTimeout(Duration.ofSeconds(180))
                .build();
    }
}

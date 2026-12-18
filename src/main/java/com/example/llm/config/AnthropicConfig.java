package com.example.llm.config;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AnthropicConfig {

    /**
     * Cliente oficial. Lee las credenciales del entorno (ANTHROPIC_API_KEY, etc.).
     * El SDK ya reintenta 408/409/429/5xx con backoff exponencial; aquí sólo fijamos límites.
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "llm.mode", havingValue = "anthropic")
    AnthropicClient anthropicClient(LlmProperties props) {
        return AnthropicOkHttpClient.builder()
                .fromEnv()
                .maxRetries(props.maxRetries())
                .timeout(props.timeout())
                .build();
    }
}

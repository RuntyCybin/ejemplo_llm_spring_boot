package com.example.llm.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuración centralizada de la capa LLM (modo, catálogo de modelos, routing, agente). */
@ConfigurationProperties(prefix = "llm")
public record LlmProperties(
        Mode mode,
        int maxRetries,
        Duration timeout,
        boolean serverSideFallbacks,
        Map<String, ModelSpec> models,
        Routing routing,
        Agent agent) {

    public enum Mode { MOCK, ANTHROPIC }

    /** Un modelo del catálogo: id de la API y precio (USD / millón de tokens). */
    public record ModelSpec(String id, double inputPricePerMtok, double outputPricePerMtok) {}

    public record Routing(
            String classify,
            String extract,
            String draftReply,
            String judge,
            String agent,
            String escalateTo,
            int longInputChars,
            List<String> fallbackChain) {}

    public record Agent(int maxSteps, double autoApproveRefundLimitEur) {}
}

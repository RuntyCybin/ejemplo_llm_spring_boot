package com.example.llm.llm;

/** Resultado tipado + metadatos operativos (modelo real usado, tokens, coste, latencia). */
public record LlmResult<T>(
        T value,
        String model,
        long inputTokens,
        long outputTokens,
        double costUsd,
        long latencyMs,
        boolean fallbackUsed) {}

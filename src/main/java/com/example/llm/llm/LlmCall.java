package com.example.llm.llm;

import com.example.llm.routing.TaskType;

/**
 * Petición agnóstica de proveedor.
 * @param effort low | medium | high (controla profundidad de razonamiento y gasto de tokens)
 */
public record LlmCall(TaskType task, String modelAlias, String system, String user, long maxTokens, String effort) {}

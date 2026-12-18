package com.example.llm.llm;

/**
 * Puerto de salida hacia el LLM. El resto de la app no conoce el SDK concreto:
 * permite cambiar de proveedor, usar un mock en CI y centralizar telemetría y fallbacks.
 */
public interface LlmGateway {

    /** Respuesta en JSON validado contra el esquema derivado de {@code type} (structured outputs). */
    <T> LlmResult<T> structured(LlmCall call, Class<T> type);

    /** Respuesta en texto libre. */
    LlmResult<String> text(LlmCall call);
}

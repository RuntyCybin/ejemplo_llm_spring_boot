package com.example.llm.pipeline;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

/** Salida estructurada del paso de clasificación (el esquema JSON se deriva de este record). */
public record TicketClassification(
        @JsonPropertyDescription("Categoría principal del ticket") Category category,
        @JsonPropertyDescription("Prioridad operativa") Priority priority,
        @JsonPropertyDescription("Sentimiento del cliente") Sentiment sentiment,
        @JsonPropertyDescription("Confianza de 0.0 a 1.0") double confidence,
        @JsonPropertyDescription("Justificación breve (una frase)") String rationale) {

    public enum Category { BILLING, TECHNICAL, SHIPPING, ACCOUNT, OTHER }
    public enum Priority { LOW, MEDIUM, HIGH, URGENT }
    public enum Sentiment { POSITIVE, NEUTRAL, NEGATIVE }
}

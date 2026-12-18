package com.example.llm.eval;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

/** Veredicto del LLM-as-judge (salida estructurada). */
public record JudgeVerdict(
        @JsonPropertyDescription("Puntuación de 1 a 5 según la rúbrica") int score,
        @JsonPropertyDescription("true si todas las afirmaciones están respaldadas por la KB") boolean grounded,
        @JsonPropertyDescription("true si responde a lo que pide el cliente") boolean addressesRequest,
        @JsonPropertyDescription("Feedback breve") String feedback) {}

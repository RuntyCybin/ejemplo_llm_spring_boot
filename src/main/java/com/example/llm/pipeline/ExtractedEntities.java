package com.example.llm.pipeline;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

public record ExtractedEntities(
        @JsonPropertyDescription("Identificadores de pedido mencionados, formato ORD-XXXX") List<String> orderIds,
        @JsonPropertyDescription("Productos mencionados") List<String> products,
        @JsonPropertyDescription("Acción que solicita el cliente, en pocas palabras") String requestedAction) {}

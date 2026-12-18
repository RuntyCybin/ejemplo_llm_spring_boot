package com.example.llm.eval;

import com.example.llm.pipeline.TicketClassification.Category;
import com.example.llm.pipeline.TicketClassification.Priority;

/** Caso del golden dataset, etiquetado a mano. */
public record EvalCase(String id, String customerId, String subject, String body,
                       Category expectedCategory, Priority expectedPriority) {}

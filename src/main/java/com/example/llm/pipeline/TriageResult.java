package com.example.llm.pipeline;

import java.util.List;

public record TriageResult(
        String ticketId,
        List<String> guardrailFlags,
        TicketClassification classification,
        ExtractedEntities entities,
        List<String> groundingArticles,
        String draftReply,
        boolean requiresHumanReview,
        List<StepTrace> trace,
        double totalCostUsd,
        long totalLatencyMs) {}

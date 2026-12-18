package com.example.llm.eval;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.example.llm.routing.TaskType;

public record EvalReport(
        Instant runAt,
        String promptVersion,
        int cases,
        Thresholds thresholds,
        List<ModelScore> results,
        Map<TaskType, String> recommendation,
        List<CaseFailure> failures) {

    public record Thresholds(double minCategoryAccuracy, double minPriorityAccuracy, double minJudgeScore) {}

    public record ModelScore(
            String alias, String modelId,
            double categoryAccuracy, double priorityAccuracy, double schemaValidRate,
            double avgJudgeScore, double groundedRate,
            double totalCostUsd, double costPer1kTicketsUsd,
            long p50LatencyMs, long p95LatencyMs,
            boolean passesClassification, boolean passesDraft) {}

    public record CaseFailure(String alias, String caseId, String field, String expected, String actual) {}
}

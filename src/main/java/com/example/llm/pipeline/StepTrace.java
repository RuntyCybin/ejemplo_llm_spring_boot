package com.example.llm.pipeline;

import com.example.llm.llm.LlmResult;

/** Traza por paso del pipeline: qué modelo se usó, por qué, cuánto costó y cuánto tardó. */
public record StepTrace(String step, String model, String routingReason, long inputTokens, long outputTokens,
                        double costUsd, long latencyMs, boolean fallbackUsed) {

    public static StepTrace of(String step, String reason, LlmResult<?> r) {
        return new StepTrace(step, r.model(), reason, r.inputTokens(), r.outputTokens(), r.costUsd(),
                r.latencyMs(), r.fallbackUsed());
    }
}

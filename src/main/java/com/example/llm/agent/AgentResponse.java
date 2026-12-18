package com.example.llm.agent;

import java.util.List;

public record AgentResponse(String answer, String stopReason, int steps, List<ToolCallTrace> toolCalls,
                            long inputTokens, long outputTokens, double costUsd) {

    public record ToolCallTrace(int step, String tool, String input, String output, boolean error) {}
}

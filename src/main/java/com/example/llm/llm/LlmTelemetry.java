package com.example.llm.llm;

import java.time.Duration;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Métricas por modelo/tarea: peticiones, tokens, coste y latencia (expuestas en /actuator/prometheus). */
@Component
public class LlmTelemetry {

    private static final Logger log = LoggerFactory.getLogger(LlmTelemetry.class);
    private final MeterRegistry registry;

    public LlmTelemetry(MeterRegistry registry) {
        this.registry = registry;
    }

    public void success(String task, String model, long in, long out, double cost, long latencyMs) {
        Counter.builder("llm.requests").tag("task", task).tag("model", model).tag("outcome", "ok").register(registry).increment();
        Counter.builder("llm.tokens").tag("model", model).tag("direction", "input").register(registry).increment(in);
        Counter.builder("llm.tokens").tag("model", model).tag("direction", "output").register(registry).increment(out);
        Counter.builder("llm.cost.usd").tag("task", task).tag("model", model).register(registry).increment(cost);
        Timer.builder("llm.latency").tag("task", task).tag("model", model).publishPercentiles(0.5, 0.95)
                .register(registry).record(Duration.ofMillis(latencyMs));
        log.info("llm_call task={} model={} in={} out={} cost_usd={} latency_ms={}", task, model, in, out,
                String.format("%.6f", cost), latencyMs);
    }

    public void failure(String task, String model, String reason) {
        Counter.builder("llm.requests").tag("task", task).tag("model", model).tag("outcome", reason).register(registry).increment();
        log.warn("llm_call_failed task={} model={} reason={}", task, model, reason);
    }
}

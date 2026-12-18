package com.example.llm.llm;

import java.util.List;
import java.util.Set;
import java.util.function.Function;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.InternalServerException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.StructuredMessage;
import com.anthropic.models.messages.StructuredMessageCreateParams;
import com.anthropic.models.messages.StructuredOutputConfig;
import com.anthropic.models.messages.Usage;
import com.example.llm.config.LlmProperties;
import com.example.llm.routing.ModelCatalog;
import com.example.llm.routing.ModelRouter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Implementación real con el SDK oficial de Anthropic.
 * Responsabilidades transversales: structured outputs, effort, fallback entre modelos,
 * gestión de refusals/max_tokens, coste y telemetría.
 */
@Component
@ConditionalOnProperty(name = "llm.mode", havingValue = "anthropic")
public class AnthropicLlmGateway implements LlmGateway {

    /** Modelos que aceptan el parámetro de fallback del lado servidor ante refusals. */
    private static final Set<String> SERVER_FALLBACK_MODELS = Set.of("claude-opus-5-5", "claude-sonnet-5-5");

    private final AnthropicClient client;
    private final ModelRouter router;
    private final ModelCatalog catalog;
    private final LlmTelemetry telemetry;
    private final boolean serverSideFallbacks;

    public AnthropicLlmGateway(AnthropicClient client, ModelRouter router, ModelCatalog catalog,
                               LlmTelemetry telemetry, LlmProperties props) {
        this.client = client;
        this.router = router;
        this.catalog = catalog;
        this.telemetry = telemetry;
        this.serverSideFallbacks = props.serverSideFallbacks();
    }

    @Override
    public <T> LlmResult<T> structured(LlmCall call, Class<T> type) {
        return withFallback(call, modelId -> {
            StructuredMessageCreateParams.Builder<T> b = base(call, modelId)
                    .outputConfig(type)
                    .outputConfig(StructuredOutputConfig.<T>builder()
                            .format(type)
                            .effort(OutputConfig.Effort.of(call.effort()))
                            .build());
            if (useServerFallback(modelId)) {
                b.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
                 .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"));
            }
            StructuredMessage<T> msg = client.messages().create(b.build());
            checkStop(msg.stopReason().orElse(null), modelId);
            T value = msg.content().stream()
                    .flatMap(c -> c.text().stream())
                    .map(t -> t.text())
                    .findFirst()
                    .orElseThrow(() -> new LlmException("Respuesta sin contenido estructurado", true, null));
            return new Attempt<>(value, msg.model().asString(), msg.usage());
        });
    }

    @Override
    public LlmResult<String> text(LlmCall call) {
        return withFallback(call, modelId -> {
            MessageCreateParams.Builder b = base(call, modelId)
                    .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(call.effort())).build());
            if (useServerFallback(modelId)) {
                b.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
                 .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"));
            }
            Message msg = client.messages().create(b.build());
            checkStop(msg.stopReason().orElse(null), modelId);
            String text = msg.content().stream()
                    .flatMap(c -> c.text().stream())
                    .map(t -> t.text())
                    .reduce("", String::concat);
            return new Attempt<>(text, msg.model().asString(), msg.usage());
        });
    }

    private MessageCreateParams.Builder base(LlmCall call, String modelId) {
        return MessageCreateParams.builder()
                .model(modelId)
                .maxTokens(call.maxTokens())
                .system(call.system())
                .addUserMessage(call.user());
    }

    private record Attempt<T>(T value, String model, Usage usage) {}

    /** Intenta el modelo elegido y, ante errores transitorios o refusals, el siguiente de la cadena. */
    private <T> LlmResult<T> withFallback(LlmCall call, Function<String, Attempt<T>> attempt) {
        List<String> chain = router.fallbackChain(call.modelAlias());
        LlmException last = null;
        for (int i = 0; i < chain.size(); i++) {
            String modelId = chain.get(i);
            long start = System.nanoTime();
            try {
                Attempt<T> a = attempt.apply(modelId);
                long latency = (System.nanoTime() - start) / 1_000_000;
                long in = a.usage().inputTokens();
                long out = a.usage().outputTokens();
                double cost = catalog.costUsd(a.model(), in, out);
                telemetry.success(call.task().name(), a.model(), in, out, cost, latency);
                return new LlmResult<>(a.value(), a.model(), in, out, cost, latency, i > 0);
            } catch (LlmException e) {
                telemetry.failure(call.task().name(), modelId, e.getMessage());
                if (!e.retryableOnOtherModel()) throw e;
                last = e;
            } catch (RateLimitException | InternalServerException | AnthropicIoException e) {
                // InternalServerException cubre 5xx, incluidos 503 y 529 (overloaded).
                // El SDK ya ha reintentado con backoff; pasamos al siguiente modelo de la cadena.
                telemetry.failure(call.task().name(), modelId, e.getClass().getSimpleName());
                last = new LlmException("Error transitorio en " + modelId, true, e);
            } catch (AnthropicServiceException e) {
                telemetry.failure(call.task().name(), modelId, "http_" + e.statusCode());
                throw new LlmException("Error no recuperable (" + e.statusCode() + ")", false, e);
            }
        }
        throw new LlmException("Todos los modelos de la cadena han fallado", false, last);
    }

    private void checkStop(StopReason reason, String modelId) {
        if (StopReason.REFUSAL.equals(reason)) {
            throw new LlmException("Refusal en " + modelId, true, null);
        }
        if (StopReason.MAX_TOKENS.equals(reason)) {
            throw new LlmException("Respuesta truncada (max_tokens) en " + modelId, false, null);
        }
    }

    private boolean useServerFallback(String modelId) {
        return serverSideFallbacks && SERVER_FALLBACK_MODELS.contains(modelId);
    }
}

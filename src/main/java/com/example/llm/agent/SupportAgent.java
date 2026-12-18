package com.example.llm.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlock;
import com.example.llm.agent.AgentResponse.ToolCallTrace;
import com.example.llm.config.LlmProperties;
import com.example.llm.llm.LlmTelemetry;
import com.example.llm.routing.ModelCatalog;
import com.example.llm.routing.ModelRouter;
import com.example.llm.routing.TaskType;
import com.example.llm.support.SupportToolExecutor;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Agente de soporte con bucle de tool use propio (Messages API):
 * el modelo decide qué herramientas llamar; el código controla límites de pasos,
 * autorización por cliente, aprobación humana de reembolsos y coste.
 */
@Service
@ConditionalOnProperty(name = "llm.mode", havingValue = "anthropic")
public class SupportAgent {

    private static final String SYSTEM = """
            Eres un agente de soporte de una tienda online. Resuelve la petición del cliente usando las herramientas.
            - Consulta los datos antes de afirmar nada; no inventes estados de pedido ni políticas.
            - Antes de crear un reembolso comprueba en la base de conocimiento que la política lo permite.
            - Si un reembolso queda pendiente de aprobación humana, díselo al cliente con claridad.
            - Responde en español, de forma breve, y termina con el siguiente paso concreto.
            """;

    private final AnthropicClient client;
    private final SupportToolExecutor tools;
    private final ModelRouter router;
    private final ModelCatalog catalog;
    private final LlmTelemetry telemetry;
    private final int maxSteps;
    private final boolean serverSideFallbacks;

    public SupportAgent(AnthropicClient client, SupportToolExecutor tools, ModelRouter router, ModelCatalog catalog,
                        LlmTelemetry telemetry, LlmProperties props) {
        this.client = client;
        this.tools = tools;
        this.router = router;
        this.catalog = catalog;
        this.telemetry = telemetry;
        this.maxSteps = props.agent().maxSteps();
        this.serverSideFallbacks = props.serverSideFallbacks();
    }

    public AgentResponse run(String customerId, String userMessage) {
        String modelId = router.route(TaskType.AGENT, ModelRouter.RoutingContext.none()).modelId();
        MessageCreateParams.Builder params = MessageCreateParams.builder()
                .model(modelId)
                .maxTokens(16000L)
                .system(SYSTEM)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.MEDIUM).build())
                .tools(toolDefinitions().stream().map(com.anthropic.models.messages.ToolUnion::ofTool).toList())
                .addUserMessage(userMessage);
        if (serverSideFallbacks && (modelId.equals("claude-opus-5-5") || modelId.equals("claude-sonnet-5-5"))) {
            params.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
                  .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"));
        }

        List<ToolCallTrace> trace = new ArrayList<>();
        long in = 0, out = 0;
        double cost = 0;

        for (int step = 1; step <= maxSteps; step++) {
            long t0 = System.nanoTime();
            Message resp = client.messages().create(params.build());
            long latency = (System.nanoTime() - t0) / 1_000_000;
            in += resp.usage().inputTokens();
            out += resp.usage().outputTokens();
            double stepCost = catalog.costUsd(resp.model().asString(), resp.usage().inputTokens(), resp.usage().outputTokens());
            cost += stepCost;
            telemetry.success("AGENT", resp.model().asString(), resp.usage().inputTokens(), resp.usage().outputTokens(),
                    stepCost, latency);

            // Se devuelve el turno completo (incluidos bloques de thinking) para mantener el historial íntegro.
            params.addMessage(resp);
            StopReason stop = resp.stopReason().orElse(StopReason.END_TURN);

            if (StopReason.TOOL_USE.equals(stop)) {
                List<ContentBlockParam> results = new ArrayList<>();
                for (ContentBlock block : resp.content()) {
                    if (block.toolUse().isEmpty()) continue;
                    ToolUseBlock call = block.toolUse().get();
                    String output;
                    boolean isError = false;
                    try {
                        Map<String, Object> input = call._input().convert(new TypeReference<Map<String, Object>>() {});
                        output = tools.dispatch(customerId, call.name(), input);
                    } catch (RuntimeException e) {
                        output = "{\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}";
                        isError = true;
                    }
                    trace.add(new ToolCallTrace(step, call.name(), call._input().toString(), output, isError));
                    results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                            .toolUseId(call.id()).content(output).isError(isError).build()));
                }
                // Todos los resultados en un único mensaje de usuario (preserva las llamadas en paralelo).
                params.addMessage(MessageParam.ofUserOfContentBlockParams(results));
                continue;
            }

            String answer = resp.content().stream().flatMap(b -> b.text().stream()).map(t -> t.text())
                    .reduce("", String::concat);
            if (StopReason.REFUSAL.equals(stop)) answer = "No puedo ayudar con esta petición. Un agente humano revisará tu caso.";
            return new AgentResponse(answer, stop.asString(), step, trace, in, out, cost);
        }
        return new AgentResponse("Se alcanzó el límite de pasos; se escala a un agente humano.", "max_steps",
                maxSteps, trace, in, out, cost);
    }

    static List<Tool> toolDefinitions() {
        return List.of(
                tool("get_customer", "Devuelve nombre, plan y país del cliente de la sesión.", Map.of(), List.of()),
                tool("list_orders", "Lista los pedidos del cliente de la sesión con estado y fecha estimada.", Map.of(), List.of()),
                tool("get_order", "Detalle de un pedido del cliente (estado, importe, fecha estimada).",
                        Map.of("order_id", Map.of("type", "string", "description", "Id con formato ORD-1234")),
                        List.of("order_id")),
                tool("search_knowledge_base", "Busca políticas y artículos de ayuda (devoluciones, envíos, facturas...).",
                        Map.of("query", Map.of("type", "string", "description", "Términos de búsqueda en español")),
                        List.of("query")),
                tool("create_refund", "Crea un reembolso para un pedido del cliente. Importes altos quedan pendientes de aprobación humana.",
                        Map.of("order_id", Map.of("type", "string"),
                               "amount_eur", Map.of("type", "number"),
                               "reason", Map.of("type", "string")),
                        List.of("order_id", "amount_eur", "reason")));
    }

    private static Tool tool(String name, String description, Map<String, Object> props, List<String> required) {
        Tool.InputSchema.Properties.Builder pb = Tool.InputSchema.Properties.builder();
        props.forEach((k, v) -> pb.putAdditionalProperty(k, JsonValue.from(v)));
        return Tool.builder()
                .name(name)
                .description(description)
                .strict(true)
                .inputSchema(Tool.InputSchema.builder()
                        .properties(pb.build())
                        .required(required)
                        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                        .build())
                .build();
    }
}

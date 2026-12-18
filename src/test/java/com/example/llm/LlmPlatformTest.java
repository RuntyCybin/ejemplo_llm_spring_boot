package com.example.llm;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import com.example.llm.eval.EvalReport;
import com.example.llm.eval.EvalRunner;
import com.example.llm.pipeline.TicketClassification.Category;
import com.example.llm.pipeline.TicketClassification.Priority;
import com.example.llm.pipeline.TicketRequest;
import com.example.llm.pipeline.TicketTriagePipeline;
import com.example.llm.routing.ModelRouter;
import com.example.llm.routing.ModelRouter.RoutingContext;
import com.example.llm.routing.TaskType;
import com.example.llm.support.SupportToolExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.annotation.DirtiesContext;

/** Tests de integración en modo mock: sin red, sin coste, deterministas (aptos para CI). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "llm.mode=mock")
@DirtiesContext
class LlmPlatformTest {

    @Autowired ModelRouter router;
    @Autowired TicketTriagePipeline pipeline;
    @Autowired EvalRunner evalRunner;
    @Autowired SupportToolExecutor tools;
    @Autowired Environment env;

    @org.junit.jupiter.api.BeforeEach
    void reset() {
        router.resetOverrides();
    }

    @Test
    void routerEscalaTicketsCriticosAlModeloPremium() {
        assertThat(router.route(TaskType.CLASSIFY, RoutingContext.none()).modelId()).isEqualTo("claude-haiku-5-5");
        assertThat(router.route(TaskType.DRAFT_REPLY, RoutingContext.none()).modelId()).isEqualTo("claude-sonnet-5-5");
        assertThat(router.route(TaskType.DRAFT_REPLY, new RoutingContext(true, false, 100)).modelId())
                .isEqualTo("claude-opus-5-5");
        assertThat(router.fallbackChain("balanced"))
                .containsExactly("claude-sonnet-5-5", "claude-opus-5-5", "claude-haiku-5-5");
    }

    @Test
    void pipelineCompletoConTrazaYCoste() {
        var r = pipeline.run(new TicketRequest("C-200", "Cobro duplicado",
                "Me habéis cobrado dos veces el pedido ORD-1002. Mi email es jorge@example.com"));
        assertThat(r.classification().category()).isEqualTo(Category.BILLING);
        assertThat(r.classification().priority()).isEqualTo(Priority.URGENT);
        assertThat(r.entities().orderIds()).containsExactly("ORD-1002");
        assertThat(r.guardrailFlags()).contains("pii:email");
        assertThat(r.groundingArticles()).contains("KB-03");
        assertThat(r.requiresHumanReview()).isTrue();               // urgente -> humano en el bucle
        assertThat(r.trace()).extracting("step").containsExactly("classify", "extract", "draft_reply");
        assertThat(r.trace().get(2).model()).isEqualTo("claude-opus-5-5"); // escalado por urgencia
        assertThat(r.totalCostUsd()).isPositive();
    }

    /** Gate de regresión: si un cambio de prompt/modelo baja la calidad, el build falla. */
    @Test
    void evalGateYSeleccionDeModelo() {
        EvalReport report = evalRunner.run(java.util.List.of("fast", "balanced", "premium"), true,
                EvalRunner.DEFAULT_THRESHOLDS);

        var premium = report.results().stream().filter(s -> s.alias().equals("premium")).findFirst().orElseThrow();
        assertThat(premium.categoryAccuracy()).isGreaterThanOrEqualTo(0.9);
        assertThat(premium.schemaValidRate()).isEqualTo(1.0);

        // El tier rápido falla en prioridades sutiles -> se recomienda el más barato que sí pasa.
        var fast = report.results().stream().filter(s -> s.alias().equals("fast")).findFirst().orElseThrow();
        assertThat(fast.passesClassification()).isFalse();
        assertThat(report.recommendation().get(TaskType.CLASSIFY)).isEqualTo("balanced");
        assertThat(fast.passesDraft()).isFalse();
        assertThat(report.recommendation().get(TaskType.DRAFT_REPLY)).isEqualTo("balanced");

        evalRunner.apply(report);
        assertThat(router.currentPolicy().get(TaskType.CLASSIFY)).isEqualTo("balanced");
    }

    @Test
    void herramientasAplicanAutorizacionYAprobacionHumana() {
        assertThat(tools.dispatch("C-300", "get_order", java.util.Map.of("order_id", "ORD-1001")))
                .contains("Pedido no encontrado");                    // pedido de otro cliente
        assertThat(tools.dispatch("C-200", "create_refund",
                java.util.Map.of("order_id", "ORD-1004", "amount_eur", 349.0, "reason", "defectuoso")))
                .contains("PENDING_HUMAN_APPROVAL");                  // supera el límite automático
        assertThat(tools.dispatch("C-200", "create_refund",
                java.util.Map.of("order_id", "ORD-1002", "amount_eur", 20.0, "reason", "retraso")))
                .contains("APPROVED");
    }

    @Test
    void servidorMcpExponeLasHerramientas() throws Exception {
        String base = "http://localhost:" + env.getProperty("local.server.port") + "/mcp";
        HttpClient http = HttpClient.newHttpClient();

        HttpResponse<String> init = http.send(mcp(base, null, """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",
                 "capabilities":{},"clientInfo":{"name":"test","version":"1"}}}"""), HttpResponse.BodyHandlers.ofString());
        assertThat(init.statusCode()).isEqualTo(200);
        String session = init.headers().firstValue("mcp-session-id").orElse(null);

        http.send(mcp(base, session, """
                {"jsonrpc":"2.0","method":"notifications/initialized"}"""), HttpResponse.BodyHandlers.ofString());

        HttpResponse<String> list = http.send(mcp(base, session, """
                {"jsonrpc":"2.0","id":2,"method":"tools/list"}"""), HttpResponse.BodyHandlers.ofString());
        assertThat(list.body()).contains("get_order", "search_knowledge_base", "create_refund");

        HttpResponse<String> call = http.send(mcp(base, session, """
                {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_order",
                 "arguments":{"customerId":"C-100","orderId":"ORD-1001"}}}"""), HttpResponse.BodyHandlers.ofString());
        assertThat(call.body()).contains("UltraBook");
    }

    private static HttpRequest mcp(String url, String session, String body) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (session != null) b.header("Mcp-Session-Id", session);
        return b.build();
    }
}

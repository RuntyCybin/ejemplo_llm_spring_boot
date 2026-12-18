package com.example.llm.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import com.example.llm.llm.LlmCall;
import com.example.llm.llm.LlmGateway;
import com.example.llm.llm.LlmResult;
import com.example.llm.pipeline.TicketClassification.Priority;
import com.example.llm.routing.ModelRouter;
import com.example.llm.routing.ModelRouter.Decision;
import com.example.llm.routing.ModelRouter.RoutingContext;
import com.example.llm.routing.TaskType;
import com.example.llm.support.SupportData;
import com.example.llm.support.SupportData.KbArticle;
import com.example.llm.support.SupportData.Plan;
import org.springframework.stereotype.Service;

/**
 * Pipeline LLM de triaje de tickets:
 * <pre>
 * guardrails(in) ─► [clasificar ‖ extraer] (modelo rápido, structured output)
 *                ─► grounding (KB + CRM)
 *                ─► redactar respuesta (modelo según criticidad)
 *                ─► guardrails(out) ─► ¿revisión humana?
 * </pre>
 */
@Service
public class TicketTriagePipeline {

    private final LlmGateway llm;
    private final ModelRouter router;
    private final Guardrails guardrails;
    private final SupportData data;

    public TicketTriagePipeline(LlmGateway llm, ModelRouter router, Guardrails guardrails, SupportData data) {
        this.llm = llm;
        this.router = router;
        this.guardrails = guardrails;
        this.data = data;
    }

    public TriageResult run(TicketRequest req) {
        long start = System.currentTimeMillis();
        List<StepTrace> trace = new ArrayList<>();

        // 1. Guardrails de entrada
        Guardrails.InputCheck input = guardrails.checkInput(req.body());
        List<String> flags = new ArrayList<>(input.flags());
        String ticket = Prompts.ticket(req.subject(), input.sanitized());
        var customer = data.customer(req.customerId());
        boolean enterprise = customer.map(c -> c.plan() == Plan.ENTERPRISE).orElse(false);
        RoutingContext ctx = new RoutingContext(false, enterprise, ticket.length());

        // 2. Clasificación y extracción en paralelo (independientes entre sí)
        Decision clsRoute = router.route(TaskType.CLASSIFY, ctx);
        Decision extRoute = router.route(TaskType.EXTRACT, ctx);
        var clsF = CompletableFuture.supplyAsync(() -> llm.structured(
                new LlmCall(TaskType.CLASSIFY, clsRoute.alias(), Prompts.CLASSIFY_SYSTEM, ticket, 1024, "low"),
                TicketClassification.class));
        var extF = CompletableFuture.supplyAsync(() -> llm.structured(
                new LlmCall(TaskType.EXTRACT, extRoute.alias(), Prompts.EXTRACT_SYSTEM, ticket, 1024, "low"),
                ExtractedEntities.class));
        LlmResult<TicketClassification> cls = clsF.join();
        LlmResult<ExtractedEntities> ext = extF.join();
        trace.add(StepTrace.of("classify", clsRoute.reason(), cls));
        trace.add(StepTrace.of("extract", extRoute.reason(), ext));

        // 3. Grounding: KB + datos de CRM/pedidos
        List<KbArticle> articles = data.searchKb(
                req.subject() + " " + input.sanitized() + " " + cls.value().category().name().toLowerCase(), 2);
        String context = buildContext(req.customerId(), ext.value());

        // 4. Redacción con modelo elegido por criticidad
        boolean urgent = cls.value().priority() == Priority.URGENT;
        Decision draftRoute = router.route(TaskType.DRAFT_REPLY, new RoutingContext(urgent, enterprise, ticket.length()));
        String draftPrompt = "<kb>\n" + articles.stream().map(a -> "[" + a.id() + "] " + a.title() + ": " + a.content())
                .collect(Collectors.joining("\n")) + "\n</kb>\n<contexto>\n" + context + "\n</contexto>\n" + ticket;
        LlmResult<String> draft = llm.text(new LlmCall(TaskType.DRAFT_REPLY, draftRoute.alias(), Prompts.DRAFT_SYSTEM,
                draftPrompt, 2048, urgent ? "high" : "medium"));
        trace.add(StepTrace.of("draft_reply", draftRoute.reason(), draft));

        // 5. Guardrails de salida + human-in-the-loop
        flags.addAll(guardrails.checkOutput(draft.value()));
        boolean humanReview = urgent
                || cls.value().confidence() < 0.6
                || flags.stream().anyMatch(f -> f.startsWith("output:") || f.equals("prompt_injection_suspected"));

        double cost = trace.stream().mapToDouble(StepTrace::costUsd).sum();
        return new TriageResult(UUID.randomUUID().toString(), flags, cls.value(), ext.value(),
                articles.stream().map(KbArticle::id).toList(), draft.value(), humanReview, trace, cost,
                System.currentTimeMillis() - start);
    }

    private String buildContext(String customerId, ExtractedEntities entities) {
        StringBuilder sb = new StringBuilder();
        data.customer(customerId).ifPresent(c -> sb.append("Cliente: ").append(c.name()).append(" (plan ")
                .append(c.plan()).append(")\n"));
        for (String id : entities.orderIds() == null ? List.<String>of() : entities.orderIds()) {
            data.order(id).filter(o -> o.customerId().equals(customerId)).ifPresent(o -> sb.append("Pedido ")
                    .append(o.id()).append(": ").append(o.product()).append(", estado ").append(o.status())
                    .append(", fecha estimada ").append(o.eta()).append('\n'));
        }
        return sb.toString();
    }
}

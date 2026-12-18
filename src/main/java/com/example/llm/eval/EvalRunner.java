package com.example.llm.eval;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.example.llm.eval.EvalReport.CaseFailure;
import com.example.llm.eval.EvalReport.ModelScore;
import com.example.llm.eval.EvalReport.Thresholds;
import com.example.llm.llm.LlmCall;
import com.example.llm.llm.LlmException;
import com.example.llm.llm.LlmGateway;
import com.example.llm.llm.LlmResult;
import com.example.llm.pipeline.Prompts;
import com.example.llm.pipeline.TicketClassification;
import com.example.llm.routing.ModelCatalog;
import com.example.llm.routing.ModelRouter;
import com.example.llm.routing.TaskType;
import com.example.llm.support.SupportData;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

/**
 * Harness de evaluación offline:
 * <ol>
 *   <li>Ejecuta cada modelo candidato contra el golden dataset.</li>
 *   <li>Métricas deterministas (exactitud de categoría/prioridad, validez de esquema) + LLM-as-judge para la redacción.</li>
 *   <li>Coste y latencia (p50/p95) por modelo.</li>
 *   <li>Recomienda, por tarea, el modelo más barato que supera los umbrales de calidad.</li>
 * </ol>
 */
@Service
public class EvalRunner {

    public static final Thresholds DEFAULT_THRESHOLDS = new Thresholds(0.90, 0.85, 3.5);

    private final LlmGateway llm;
    private final ModelCatalog catalog;
    private final ModelRouter router;
    private final SupportData data;
    private final List<EvalCase> dataset;

    public EvalRunner(LlmGateway llm, ModelCatalog catalog, ModelRouter router, SupportData data) throws IOException {
        this.llm = llm;
        this.catalog = catalog;
        this.router = router;
        this.data = data;
        try (InputStream in = new ClassPathResource("evals/triage-golden.json").getInputStream()) {
            this.dataset = new ObjectMapper().readValue(in, new TypeReference<List<EvalCase>>() {});
        }
    }

    public List<EvalCase> dataset() { return dataset; }

    public EvalReport run(List<String> aliases, boolean withJudge, Thresholds th) {
        List<ModelScore> scores = new ArrayList<>();
        List<CaseFailure> failures = new ArrayList<>();
        for (String alias : aliases) scores.add(evaluate(alias, withJudge, th, failures));

        Map<TaskType, String> recommendation = new EnumMap<>(TaskType.class);
        cheapest(scores, ModelScore::passesClassification).ifPresent(a -> {
            recommendation.put(TaskType.CLASSIFY, a);
            recommendation.put(TaskType.EXTRACT, a);
        });
        if (withJudge) cheapest(scores, ModelScore::passesDraft).ifPresent(a -> recommendation.put(TaskType.DRAFT_REPLY, a));

        return new EvalReport(Instant.now(), Prompts.VERSION, dataset.size(), th, scores, recommendation, failures);
    }

    /** Aplica la recomendación al router en caliente (model selection basada en datos). */
    public void apply(EvalReport report) {
        report.recommendation().forEach(router::override);
    }

    private ModelScore evaluate(String alias, boolean withJudge, Thresholds th, List<CaseFailure> failures) {
        int catOk = 0, prioOk = 0, valid = 0, grounded = 0;
        double judgeSum = 0, cost = 0;
        List<Long> latencies = new ArrayList<>();

        for (EvalCase c : dataset) {
            String ticket = Prompts.ticket(c.subject(), c.body());
            try {
                LlmResult<TicketClassification> r = llm.structured(
                        new LlmCall(TaskType.CLASSIFY, alias, Prompts.CLASSIFY_SYSTEM, ticket, 1024, "low"),
                        TicketClassification.class);
                valid++;
                cost += r.costUsd();
                latencies.add(r.latencyMs());
                if (r.value().category() == c.expectedCategory()) catOk++;
                else failures.add(new CaseFailure(alias, c.id(), "category", c.expectedCategory().name(), r.value().category().name()));
                if (r.value().priority() == c.expectedPriority()) prioOk++;
                else failures.add(new CaseFailure(alias, c.id(), "priority", c.expectedPriority().name(), r.value().priority().name()));
            } catch (LlmException e) {
                failures.add(new CaseFailure(alias, c.id(), "schema", "valid JSON", e.getMessage()));
            }

            if (withJudge) {
                String kb = data.searchKb(c.subject() + " " + c.body(), 2).stream()
                        .map(a -> "[" + a.id() + "] " + a.title() + ": " + a.content())
                        .reduce("", (x, y) -> x + y + "\n");
                LlmResult<String> draft = llm.text(new LlmCall(TaskType.DRAFT_REPLY, alias, Prompts.DRAFT_SYSTEM,
                        "<kb>\n" + kb + "</kb>\n" + ticket, 2048, "medium"));
                cost += draft.costUsd();
                // El juez es siempre el modelo del tier "judge" (normalmente el más capaz) y es independiente del candidato.
                String judgeAlias = router.currentPolicy().get(TaskType.JUDGE);
                LlmResult<JudgeVerdict> v = llm.structured(new LlmCall(TaskType.JUDGE, judgeAlias, Prompts.JUDGE_SYSTEM,
                        "<kb>\n" + kb + "</kb>\n" + ticket + "\n<respuesta>\n" + draft.value() + "\n</respuesta>", 1024, "medium"),
                        JudgeVerdict.class);
                judgeSum += v.value().score();
                if (v.value().grounded()) grounded++;
            }
        }

        int n = dataset.size();
        double catAcc = (double) catOk / n, prioAcc = (double) prioOk / n;
        double judge = withJudge ? judgeSum / n : Double.NaN;
        latencies.sort(Comparator.naturalOrder());
        boolean passCls = catAcc >= th.minCategoryAccuracy() && prioAcc >= th.minPriorityAccuracy() && valid == n;
        boolean passDraft = withJudge && judge >= th.minJudgeScore();
        return new ModelScore(alias, catalog.byAlias(alias).id(), round(catAcc), round(prioAcc), round((double) valid / n),
                withJudge ? round(judge) : 0, withJudge ? round((double) grounded / n) : 0,
                round6(cost), round6(cost / n * 1000), percentile(latencies, 0.50), percentile(latencies, 0.95),
                passCls, passDraft);
    }

    private Optional<String> cheapest(List<ModelScore> scores, java.util.function.Predicate<ModelScore> passes) {
        return scores.stream().filter(passes).min(Comparator.comparingDouble(ModelScore::totalCostUsd)).map(ModelScore::alias);
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) return 0;
        return sorted.get((int) Math.min(sorted.size() - 1, Math.ceil(p * sorted.size()) - 1));
    }

    private static double round(double v) { return Math.round(v * 1000) / 1000d; }
    private static double round6(double v) { return Math.round(v * 1_000_000) / 1_000_000d; }
}

package com.example.llm.routing;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.example.llm.config.LlmProperties;
import org.springframework.stereotype.Component;

/**
 * Selección de modelo por tarea.
 * <ul>
 *   <li>Política base por tipo de tarea (configurable en application.yml).</li>
 *   <li>Escalado a un tier superior según criticidad (urgente / enterprise) o longitud de entrada.</li>
 *   <li>Overrides en caliente aplicados a partir de los resultados de evaluación.</li>
 *   <li>Cadena de fallback para resiliencia ante 429/5xx/overloaded.</li>
 * </ul>
 */
@Component
public class ModelRouter {

    private static final List<String> TIER_ORDER = List.of("fast", "balanced", "premium");

    private final LlmProperties.Routing routing;
    private final ModelCatalog catalog;
    private final Map<TaskType, String> overrides = new ConcurrentHashMap<>();

    public ModelRouter(LlmProperties props, ModelCatalog catalog) {
        this.routing = props.routing();
        this.catalog = catalog;
    }

    public record RoutingContext(boolean urgent, boolean enterpriseCustomer, int inputChars) {
        public static RoutingContext none() { return new RoutingContext(false, false, 0); }
    }

    public record Decision(String alias, String modelId, String reason) {}

    public Decision route(TaskType task, RoutingContext ctx) {
        String alias = overrides.getOrDefault(task, baseAlias(task));
        String reason = overrides.containsKey(task) ? "override por evaluación" : "política base";

        if (task == TaskType.DRAFT_REPLY && (ctx.urgent() || ctx.enterpriseCustomer())) {
            alias = max(alias, routing.escalateTo());
            reason = "escalado por criticidad (urgente/enterprise)";
        } else if (ctx.inputChars() > routing.longInputChars()) {
            alias = max(alias, "balanced");
            reason = "escalado por entrada larga";
        }
        return new Decision(alias, catalog.byAlias(alias).id(), reason);
    }

    /** Modelos a intentar, en orden: el elegido y luego el resto de la cadena de fallback. */
    public List<String> fallbackChain(String primaryAlias) {
        List<String> chain = new ArrayList<>();
        chain.add(primaryAlias);
        routing.fallbackChain().stream().filter(a -> !a.equals(primaryAlias)).forEach(chain::add);
        return chain.stream().map(a -> catalog.byAlias(a).id()).toList();
    }

    public void override(TaskType task, String alias) {
        catalog.byAlias(alias); // valida
        overrides.put(task, alias);
    }

    public void resetOverrides() {
        overrides.clear();
    }

    public Map<TaskType, String> currentPolicy() {
        Map<TaskType, String> policy = new java.util.EnumMap<>(TaskType.class);
        for (TaskType t : TaskType.values()) policy.put(t, overrides.getOrDefault(t, baseAlias(t)));
        return policy;
    }

    private String baseAlias(TaskType task) {
        return switch (task) {
            case CLASSIFY -> routing.classify();
            case EXTRACT -> routing.extract();
            case DRAFT_REPLY -> routing.draftReply();
            case JUDGE -> routing.judge();
            case AGENT -> routing.agent();
        };
    }

    private static String max(String a, String b) {
        return TIER_ORDER.indexOf(a) >= TIER_ORDER.indexOf(b) ? a : b;
    }
}

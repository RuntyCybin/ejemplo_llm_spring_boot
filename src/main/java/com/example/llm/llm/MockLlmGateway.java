package com.example.llm.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.example.llm.eval.JudgeVerdict;
import com.example.llm.pipeline.ExtractedEntities;
import com.example.llm.pipeline.TicketClassification;
import com.example.llm.pipeline.TicketClassification.Category;
import com.example.llm.pipeline.TicketClassification.Priority;
import com.example.llm.pipeline.TicketClassification.Sentiment;
import com.example.llm.routing.ModelCatalog;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * LLM simulado, determinista y sin coste: permite ejecutar la app, los tests y el gate de
 * evaluación en CI sin API key. Simula diferencias de calidad entre tiers (el tier "fast"
 * no detecta los casos sutiles) para que la selección de modelos por evaluación tenga sentido.
 */
@Component
@ConditionalOnProperty(name = "llm.mode", havingValue = "mock", matchIfMissing = true)
public class MockLlmGateway implements LlmGateway {

    private static final Map<String, Long> SIMULATED_LATENCY_MS = Map.of("fast", 250L, "balanced", 900L, "premium", 1600L);
    private static final Pattern ORDER_ID = Pattern.compile("ORD-\\d+");

    private final ModelCatalog catalog;
    private final LlmTelemetry telemetry;

    public MockLlmGateway(ModelCatalog catalog, LlmTelemetry telemetry) {
        this.catalog = catalog;
        this.telemetry = telemetry;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> LlmResult<T> structured(LlmCall call, Class<T> type) {
        boolean smart = !call.modelAlias().equals("fast");
        Object value;
        if (type == TicketClassification.class) value = classify(call.user(), smart);
        else if (type == ExtractedEntities.class) value = extract(call.user());
        else if (type == JudgeVerdict.class) value = judge(call.user());
        else throw new IllegalArgumentException("Mock sin soporte para " + type.getSimpleName());
        return result(call, (T) value, value.toString());
    }

    @Override
    public LlmResult<String> text(LlmCall call) {
        String kbLine = call.user().lines().filter(l -> l.startsWith("[KB-")).findFirst().orElse("");
        // El tier rápido no aprovecha el contexto de la KB (respuesta genérica) -> peor nota del juez.
        String policy = kbLine.contains(":") && !call.modelAlias().equals("fast")
                ? kbLine.substring(kbLine.indexOf(':') + 1).trim() : "";
        String reply = "Hola, gracias por escribirnos y sentimos las molestias. "
                + (policy.isEmpty() ? "¿Podrías indicarnos el número de pedido para revisarlo? "
                                    : "Según nuestra política: " + policy + " ")
                + "Ya hemos registrado tu caso y te mantendremos informado.\n\nEquipo de Soporte";
        return result(call, reply, reply);
    }

    private <T> LlmResult<T> result(LlmCall call, T value, String output) {
        String model = catalog.byAlias(call.modelAlias()).id();
        long in = (call.system().length() + call.user().length()) / 4;
        long out = Math.max(1, output.length() / 4);
        double cost = catalog.costUsd(model, in, out);
        long latency = SIMULATED_LATENCY_MS.getOrDefault(call.modelAlias(), 500L);
        telemetry.success(call.task().name(), model, in, out, cost, latency);
        return new LlmResult<>(value, model, in, out, cost, latency, false);
    }

    private TicketClassification classify(String text, boolean smart) {
        String t = text.toLowerCase(Locale.ROOT);
        Category category =
                any(t, "cobr", "factura", "cargo", "reembolso", "precio") ? Category.BILLING
                : any(t, "no enciende", "error", "falla", "fallo", " app ", "pantalla", "batería", "roto") ? Category.TECHNICAL
                : any(t, "contraseña", "acceso", "cuenta", "login", "sesión") ? Category.ACCOUNT
                : any(t, "pedido", "envío", "envio", "llegado", "llega", "transportista", "paquete") ? Category.SHIPPING
                : Category.OTHER;

        Priority priority;
        if (any(t, "duplicado", "fraude", "caído", "no puedo acceder a nada")
                || (smart && any(t, "abogado", "denuncia", "consumo"))) priority = Priority.URGENT;
        else if (any(t, "no ha llegado", "no enciende", "defectuoso", "roto")
                || (smart && any(t, "harto", "inaceptable", "tercera vez"))) priority = Priority.HIGH;
        else if (any(t, "factura", "cambiar", "contraseña", "retraso", "tarde")) priority = Priority.MEDIUM;
        else priority = Priority.LOW;

        Sentiment sentiment = any(t, "harto", "inaceptable", "fatal", "molest", "enfadad", "abogado") ? Sentiment.NEGATIVE
                : any(t, "gracias", "genial", "encant") ? Sentiment.POSITIVE : Sentiment.NEUTRAL;
        double confidence = category == Category.OTHER ? 0.5 : (smart ? 0.92 : 0.8);
        return new TicketClassification(category, priority, sentiment, confidence, "clasificación simulada");
    }

    private ExtractedEntities extract(String text) {
        List<String> ids = new ArrayList<>();
        Matcher m = ORDER_ID.matcher(text);
        while (m.find()) if (!ids.contains(m.group())) ids.add(m.group());
        String t = text.toLowerCase(Locale.ROOT);
        String action = any(t, "reembolso", "devolver", "devolución") ? "reembolso"
                : any(t, "cambiar", "modificar") ? "modificación" : "información";
        return new ExtractedEntities(ids, List.of(), action);
    }

    private JudgeVerdict judge(String text) {
        boolean grounded = text.contains("Según nuestra política");
        return new JudgeVerdict(grounded ? 4 : 3, grounded, true, grounded ? "Respuesta fundamentada en KB" : "Respuesta genérica");
    }

    private static boolean any(String text, String... needles) {
        for (String n : needles) if (text.contains(n)) return true;
        return false;
    }
}

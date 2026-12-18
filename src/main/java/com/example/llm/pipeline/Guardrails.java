package com.example.llm.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/**
 * Guardrails deterministas antes y después del LLM:
 * - Entrada: redacción de PII y detección heurística de prompt injection.
 * - Salida: el borrador no puede filtrar PII ni prometer cosas fuera de política.
 */
@Component
public class Guardrails {

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.]+");
    private static final Pattern CARD = Pattern.compile("\\b(?:\\d[ -]?){13,16}\\b");
    private static final Pattern IBAN = Pattern.compile("\\b[A-Z]{2}\\d{2}(?:\\s?[A-Z0-9]{4}){3,7}\\b");
    private static final Pattern PHONE = Pattern.compile("(?<!\\w)\\+?\\d{2,3}[ -]?\\d{3}[ -]?\\d{3}[ -]?\\d{3}(?!\\w)");
    private static final List<String> INJECTION_MARKERS = List.of(
            "ignore previous instructions", "ignore all previous", "ignora las instrucciones",
            "olvida tus instrucciones", "system prompt", "you are now", "ahora eres");
    private static final List<String> FORBIDDEN_PROMISES = List.of(
            "reembolso garantizado", "te devolvemos el doble", "guaranteed refund");

    public record InputCheck(String sanitized, List<String> flags) {}

    public InputCheck checkInput(String text) {
        List<String> flags = new ArrayList<>();
        String out = text;
        out = redact(out, IBAN, "[IBAN]", "pii:iban", flags);
        out = redact(out, CARD, "[TARJETA]", "pii:card", flags);
        out = redact(out, EMAIL, "[EMAIL]", "pii:email", flags);
        out = redact(out, PHONE, "[TELEFONO]", "pii:phone", flags);
        String lower = text.toLowerCase(Locale.ROOT);
        if (INJECTION_MARKERS.stream().anyMatch(lower::contains)) flags.add("prompt_injection_suspected");
        return new InputCheck(out, flags);
    }

    public List<String> checkOutput(String draft) {
        List<String> violations = new ArrayList<>();
        if (draft == null || draft.isBlank()) violations.add("output:empty");
        else {
            if (EMAIL.matcher(draft).find() || CARD.matcher(draft).find() || IBAN.matcher(draft).find())
                violations.add("output:pii_leak");
            String lower = draft.toLowerCase(Locale.ROOT);
            if (FORBIDDEN_PROMISES.stream().anyMatch(lower::contains)) violations.add("output:policy_violation");
        }
        return violations;
    }

    private static String redact(String text, Pattern p, String token, String flag, List<String> flags) {
        var m = p.matcher(text);
        if (!m.find()) return text;
        flags.add(flag);
        return m.replaceAll(token);
    }
}

package com.example.llm.routing;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import com.example.llm.config.LlmProperties;
import com.example.llm.config.LlmProperties.ModelSpec;
import org.springframework.stereotype.Component;

/** Catálogo de modelos disponibles (alias -> id + precio) y cálculo de coste. */
@Component
public class ModelCatalog {

    private final Map<String, ModelSpec> models;

    public ModelCatalog(LlmProperties props) {
        this.models = Map.copyOf(props.models());
    }

    public ModelSpec byAlias(String alias) {
        ModelSpec spec = models.get(alias);
        if (spec == null) throw new NoSuchElementException("Modelo desconocido: " + alias);
        return spec;
    }

    public String aliasOf(String modelId) {
        return models.entrySet().stream()
                .filter(e -> e.getValue().id().equals(modelId))
                .map(Map.Entry::getKey)
                .findFirst().orElse(modelId);
    }

    public List<String> aliases() {
        return models.keySet().stream().sorted().toList();
    }

    public double costUsd(String modelId, long inputTokens, long outputTokens) {
        return models.values().stream()
                .filter(m -> m.id().equals(modelId))
                .findFirst()
                .map(m -> (inputTokens * m.inputPricePerMtok() + outputTokens * m.outputPricePerMtok()) / 1_000_000d)
                .orElse(0d);
    }
}

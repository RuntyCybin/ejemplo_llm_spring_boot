# Ejemplo: infraestructura LLM en producción con Spring Boot

Servicio de soporte al cliente (tienda online) que muestra las piezas típicas de una plataforma LLM en producción:

| Requisito de la oferta | Dónde está en el código |
|---|---|
| **LLM pipelines** | `pipeline/TicketTriagePipeline`: guardrails → clasificación ‖ extracción (en paralelo, *structured outputs*) → grounding en KB/CRM → redacción → guardrails de salida → revisión humana |
| **Evaluations** | `eval/EvalRunner` + `resources/evals/triage-golden.json`: golden dataset, métricas deterministas, LLM-as-judge con rúbrica, coste y latencia p50/p95, y gate de regresión en CI |
| **Model selection** | `routing/ModelRouter`: política por tarea, escalado por criticidad, cadena de fallback, y *overrides* aplicados a partir del resultado de las evaluaciones (el más barato que supera los umbrales) |
| **Agents** | `agent/SupportAgent`: bucle de *tool use* propio sobre la Messages API con límite de pasos, autorización por código y aprobación humana de reembolsos |
| **MCP servers** | `mcp/SupportMcpTools`: servidor MCP (Streamable HTTP en `/mcp`) que expone las mismas herramientas a Claude Code, Claude Desktop u otros agentes |

Stack: Java 21 · Spring Boot 4.1 · SDK oficial de Anthropic para Java 3.24 · Spring AI MCP Server 2.1 (SDK de MCP para Java) · Micrometer/Prometheus.

## Arquitectura

```
                       ┌──────────────────────── Spring Boot ─────────────────────────┐
 POST /api/tickets ──► │ TicketTriagePipeline                                          │
                       │   Guardrails(in: PII, injection)                              │
                       │   ├─ classify  ─┐  ModelRouter ──► LlmGateway ──► Claude API   │
                       │   └─ extract   ─┘   (tier por tarea,   │  (structured output,  │
                       │   grounding KB + CRM  escalado,        │   effort, fallback,   │
                       │   draft_reply         fallback chain)  │   refusals, coste)    │
                       │   Guardrails(out) → ¿revisión humana?  └─► LlmTelemetry ──► /actuator/prometheus
                       │                                                                │
 POST /api/evals/run ─►│ EvalRunner: golden set × modelos → métricas → recomendación ──► ModelRouter.override
                       │                                                                │
 POST /api/agent/chat ►│ SupportAgent (bucle tool use) ─┐                               │
                       │                                ├─► SupportToolExecutor (authz,  │
 MCP  /mcp ───────────►│ SupportMcpTools (MCP server) ──┘    límites, human-in-the-loop) │
                       └────────────────────────────────────────────────────────────────┘
```

## Decisiones de diseño (lo que contaría en una entrevista)

- **Gateway como puerto** (`LlmGateway`): el dominio no conoce el SDK. Hay dos adaptadores: `AnthropicLlmGateway` (real) y `MockLlmGateway` (determinista, sin coste) para CI y demos.
- **Structured outputs** en vez de parsear texto: el esquema JSON se deriva de records Java (`TicketClassification`, `ExtractedEntities`, `JudgeVerdict`), así que la respuesta llega tipada y validada.
- **Selección de modelo basada en datos**: el router parte de una política (Haiku para clasificar, Sonnet para redactar, Opus para casos críticos/juez/agente). La evaluación mide calidad, coste por 1.000 tickets y latencia, y recomienda **el modelo más barato que supera los umbrales**; `?apply=true` lo aplica en caliente.
- **Resiliencia**: el SDK reintenta 408/409/429/5xx con backoff; si aun así falla, o el modelo devuelve `refusal`, el gateway pasa al siguiente modelo de la cadena de fallback. `max_tokens` se trata como error no recuperable (no se devuelven respuestas truncadas). En Opus 5.5 / Sonnet 5.5 se activan además los *fallbacks* del lado servidor (`fallbacks: "default"`, beta `server-side-fallback-2026-07-01`); se desactiva con `llm.server-side-fallbacks=false`.
- **Control de coste**: `effort` por tarea (`low` para clasificar, `high` sólo en urgentes), tokens y coste por llamada en métricas (`llm_cost_usd_total`, `llm_tokens_total`, `llm_latency_seconds`) y en la traza de cada respuesta.
- **Seguridad**: redacción de PII antes de enviar al modelo, contenido del usuario delimitado en `<ticket>` y tratado como datos, detección heurística de prompt injection, validación de la salida, y **autorización en el código de las herramientas** (un cliente sólo ve sus pedidos; reembolsos > 50 € quedan pendientes de un humano), no en el prompt.
- **Una sola implementación de herramientas** (`SupportToolExecutor`) compartida por el agente y el servidor MCP.
- **Evals como gate de CI**: `LlmPlatformTest.evalGateYSeleccionDeModelo` falla el build si la calidad cae por debajo de los umbrales.

## Ejecutar

Requisitos: Java 21 y Maven.

```bash
# Modo mock (por defecto): sin API key ni coste
mvn spring-boot:run

# Modo real con Claude
export ANTHROPIC_API_KEY=sk-ant-...
LLM_MODE=anthropic mvn spring-boot:run

# Tests (modo mock, deterministas)
mvn test
```

> El modo mock simula diferencias de calidad entre tiers (el tier rápido falla en prioridades sutiles y redacta respuestas genéricas) para que la selección de modelos tenga sentido sin gastar tokens. Los números reales salen al ejecutar el eval con `LLM_MODE=anthropic`.

### Pipeline

```bash
curl -s -X POST localhost:8080/api/tickets/triage -H 'Content-Type: application/json' -d '{
  "customerId": "C-200",
  "subject": "Cobro duplicado",
  "body": "Me habéis cobrado dos veces el pedido ORD-1002. Mi email es jorge@example.com"
}'
```

Devuelve clasificación, entidades, artículos de KB usados, borrador, `requiresHumanReview` y una traza por paso (modelo, motivo del routing, tokens, coste, latencia, si hubo fallback).

### Evaluación y selección de modelo

```bash
# Ejecuta el golden set contra fast/balanced/premium con LLM-as-judge
curl -s -X POST 'localhost:8080/api/evals/run'

# Igual, pero aplicando la recomendación al router
curl -s -X POST 'localhost:8080/api/evals/run?apply=true'
curl -s localhost:8080/api/evals/routing
```

Resultado en modo mock:

| tier | modelo | exactitud categoría | exactitud prioridad | nota del juez | USD / 1.000 tickets | ¿pasa? |
|---|---|---|---|---|---|---|
| fast | claude-haiku-5-5 | 1.00 | 0.80 | 3.0 | ~0.08 | no |
| balanced | claude-sonnet-5-5 | 1.00 | 1.00 | 3.6 | ~1.7 | **sí → recomendado** |
| premium | claude-opus-5-5 | 1.00 | 1.00 | 3.6 | ~3.4 | sí |

### Agente (requiere `LLM_MODE=anthropic`)

```bash
curl -s -X POST localhost:8080/api/agent/chat -H 'Content-Type: application/json' -d '{
  "customerId": "C-300",
  "message": "Mi cargador ORD-1003 lleva días de retraso, quiero el reembolso"
}'
```

La respuesta incluye cada llamada a herramienta, el número de pasos, los tokens y el coste.

### Servidor MCP

Con la app arrancada, conéctalo desde Claude Code:

```bash
claude mcp add --transport http support-tools http://localhost:8080/mcp
```

Herramientas: `get_customer`, `list_orders`, `get_order`, `search_knowledge_base`, `create_refund` (marcada como destructiva en sus anotaciones MCP).

### Observabilidad

```bash
curl -s localhost:8080/actuator/prometheus | grep llm_
```

## Estructura

```
src/main/java/com/example/llm
├── config/     LlmProperties (catálogo de modelos y precios, routing), cliente Anthropic
├── llm/        LlmGateway, AnthropicLlmGateway, MockLlmGateway, LlmTelemetry
├── routing/    ModelCatalog, ModelRouter, TaskType
├── pipeline/   TicketTriagePipeline, Guardrails, Prompts (versionados), DTOs
├── eval/       EvalRunner, EvalReport, JudgeVerdict, EvalCase
├── agent/      SupportAgent (bucle de tool use)
├── mcp/        SupportMcpTools (servidor MCP)
├── support/    SupportData (CRM/pedidos/KB simulados), SupportToolExecutor
└── api/        Controladores REST
```

## Siguientes pasos para producción real

- Sustituir la búsqueda léxica de la KB por embeddings y una base vectorial (pgvector).
- Persistir los informes de evaluación y comparar contra la línea base en cada PR.
- Prompt caching del prompt de sistema y de la KB, y Message Batches para evaluaciones grandes (50 % más baratas).
- Autenticación OAuth en el endpoint MCP y rate limiting por cliente.
- Trazas OpenTelemetry por petición (`traceparent`) que unan pipeline, llamadas al LLM y herramientas.

package com.example.llm.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.example.llm.support.SupportToolExecutor;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Servidor MCP (Streamable HTTP en /mcp). Expone las mismas herramientas de negocio que usa el agente
 * para que cualquier cliente MCP (Claude Code, Claude Desktop, otros agentes) pueda usarlas.
 *
 * Las herramientas se registran de forma programática con el SDK oficial de MCP y esquemas JSON explícitos:
 * el contrato queda versionado en código y no depende de generación de esquemas por reflexión.
 */
@Configuration
public class SupportMcpTools {

    private static final Map<String, Object> CUSTOMER_ID = prop("string", "Id del cliente, p.ej. C-100");
    private static final Map<String, Object> ORDER_ID = prop("string", "Id del pedido, formato ORD-1234");

    @Bean
    List<SyncToolSpecification> supportToolSpecifications(SupportToolExecutor tools) {
        return List.of(
                tool("get_customer", "Devuelve nombre, plan y país de un cliente.", readOnly(),
                        schema(Map.of("customerId", CUSTOMER_ID)),
                        a -> tools.getCustomer(s(a, "customerId")), tools),
                tool("list_orders", "Lista los pedidos de un cliente con estado y fecha estimada.", readOnly(),
                        schema(Map.of("customerId", CUSTOMER_ID)),
                        a -> tools.listOrders(s(a, "customerId")), tools),
                tool("get_order", "Detalle de un pedido de un cliente (estado, importe, fecha estimada).", readOnly(),
                        schema(Map.of("customerId", CUSTOMER_ID, "orderId", ORDER_ID)),
                        a -> tools.getOrder(s(a, "customerId"), s(a, "orderId")), tools),
                tool("search_knowledge_base", "Busca políticas de soporte (devoluciones, envíos, facturas, garantía).", readOnly(),
                        schema(Map.of("query", prop("string", "Términos de búsqueda en español"))),
                        a -> tools.searchKnowledgeBase(s(a, "query")), tools),
                tool("create_refund", "Crea un reembolso. Por encima del límite automático queda pendiente de aprobación humana.",
                        new ToolAnnotations("Crear reembolso", false, true, false, false, false),
                        schema(Map.of("customerId", CUSTOMER_ID, "orderId", ORDER_ID,
                                "amountEur", prop("number", "Importe en euros"),
                                "reason", prop("string", "Motivo del reembolso"))),
                        a -> tools.createRefund(s(a, "customerId"), s(a, "orderId"),
                                ((Number) a.get("amountEur")).doubleValue(), s(a, "reason")), tools));
    }

    private static SyncToolSpecification tool(String name, String description, ToolAnnotations annotations,
                                              Map<String, Object> inputSchema,
                                              Function<Map<String, Object>, Object> handler,
                                              SupportToolExecutor tools) {
        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder().name(name).description(description)
                        .inputSchema(inputSchema).annotations(annotations).build())
                .callHandler((exchange, request) -> {
                    try {
                        Object result = handler.apply(request.arguments());
                        return CallToolResult.builder().addTextContent(tools.toJson(result)).isError(false).build();
                    } catch (RuntimeException e) {
                        return CallToolResult.builder().addTextContent("Error: " + e.getMessage()).isError(true).build();
                    }
                })
                .build();
    }

    private static Map<String, Object> schema(Map<String, Map<String, Object>> properties) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.copyOf(properties.keySet()));
        schema.put("additionalProperties", false);
        return schema;
    }

    private static Map<String, Object> prop(String type, String description) {
        return Map.of("type", type, "description", description);
    }

    private static ToolAnnotations readOnly() {
        return new ToolAnnotations(null, true, false, true, false, false);
    }

    private static String s(Map<String, Object> args, String key) {
        Object v = args == null ? null : args.get(key);
        if (v == null) throw new IllegalArgumentException("Falta el parámetro " + key);
        return v.toString();
    }
}

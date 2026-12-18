package com.example.llm.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.example.llm.config.LlmProperties;
import com.example.llm.support.SupportData.Order;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/**
 * Única implementación de las herramientas de negocio, compartida por el agente (tool use)
 * y por el servidor MCP. La autorización se aplica AQUÍ (por código), no en el prompt:
 * un cliente sólo puede ver/operar sus propios pedidos y los reembolsos grandes requieren humano.
 */
@Component
public class SupportToolExecutor {

    private final SupportData data;
    private final double refundLimit;
    private final ObjectMapper json = new ObjectMapper();

    public SupportToolExecutor(SupportData data, LlmProperties props) {
        this.data = data;
        this.refundLimit = props.agent().autoApproveRefundLimitEur();
    }

    public Object getCustomer(String customerId) {
        return data.customer(customerId).<Object>map(c -> c).orElse(error("Cliente no encontrado"));
    }

    public Object listOrders(String customerId) {
        return data.ordersOf(customerId);
    }

    public Object getOrder(String customerId, String orderId) {
        return ownedOrder(customerId, orderId).<Object>map(o -> o).orElse(error("Pedido no encontrado para este cliente"));
    }

    public Object searchKnowledgeBase(String query) {
        return data.searchKb(query, 3);
    }

    public Object createRefund(String customerId, String orderId, double amountEur, String reason) {
        var order = ownedOrder(customerId, orderId);
        if (order.isEmpty()) return error("Pedido no encontrado para este cliente");
        if (amountEur <= 0 || amountEur > order.get().amountEur()) return error("Importe inválido para el pedido");
        boolean auto = amountEur <= refundLimit;
        var refund = data.createRefund(orderId, amountEur, reason, auto);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("refund", refund);
        out.put("note", auto ? "Aprobado automáticamente" : "Supera " + refundLimit + " EUR: queda pendiente de aprobación humana");
        return out;
    }

    /** Dispatcher para el bucle de tool use del agente. {@code customerId} viene de la sesión, no del modelo. */
    public String dispatch(String customerId, String tool, Map<String, Object> in) {
        Object result = switch (tool) {
            case "get_customer" -> getCustomer(customerId);
            case "list_orders" -> listOrders(customerId);
            case "get_order" -> getOrder(customerId, str(in, "order_id"));
            case "search_knowledge_base" -> searchKnowledgeBase(str(in, "query"));
            case "create_refund" -> createRefund(customerId, str(in, "order_id"),
                    ((Number) in.get("amount_eur")).doubleValue(), str(in, "reason"));
            default -> error("Herramienta desconocida: " + tool);
        };
        return toJson(result);
    }

    public String toJson(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private java.util.Optional<Order> ownedOrder(String customerId, String orderId) {
        return data.order(orderId).filter(o -> o.customerId().equals(customerId));
    }

    private static String str(Map<String, Object> in, String key) {
        Object v = in.get(key);
        if (v == null) throw new IllegalArgumentException("Falta el parámetro " + key);
        return v.toString();
    }

    private static Map<String, Object> error(String msg) {
        return Map.of("error", msg);
    }

    public static final List<String> TOOL_NAMES =
            List.of("get_customer", "list_orders", "get_order", "search_knowledge_base", "create_refund");
}

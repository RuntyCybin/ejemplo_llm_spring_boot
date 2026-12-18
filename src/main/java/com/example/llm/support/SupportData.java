package com.example.llm.support;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.stereotype.Service;

/**
 * Sistema de negocio simulado (CRM + pedidos + base de conocimiento).
 * Lo usan el pipeline (grounding), el agente (tool use) y el servidor MCP.
 */
@Service
public class SupportData {

    public enum Plan { FREE, PRO, ENTERPRISE }

    public record Customer(String id, String name, Plan plan, String country) {}
    public record Order(String id, String customerId, String product, double amountEur, String status, String eta) {}
    public record KbArticle(String id, String title, String content, List<String> tags) {}
    public record Refund(String id, String orderId, double amountEur, String reason, String status) {}

    private final Map<String, Customer> customers = Map.of(
            "C-100", new Customer("C-100", "Lucía Martín", Plan.ENTERPRISE, "ES"),
            "C-200", new Customer("C-200", "Jorge Pérez", Plan.PRO, "ES"),
            "C-300", new Customer("C-300", "Ana Ruiz", Plan.FREE, "MX"));

    private final Map<String, Order> orders = Map.of(
            "ORD-1001", new Order("ORD-1001", "C-100", "Portátil UltraBook 14", 1299.0, "DELIVERED", "2026-12-02"),
            "ORD-1002", new Order("ORD-1002", "C-200", "Auriculares NoiseOff", 89.9, "IN_TRANSIT", "2026-12-20"),
            "ORD-1003", new Order("ORD-1003", "C-300", "Cargador USB-C 65W", 29.9, "DELAYED", "2026-12-10"),
            "ORD-1004", new Order("ORD-1004", "C-200", "Monitor 27 4K", 349.0, "DELIVERED", "2026-11-28"));

    private final List<KbArticle> kb = List.of(
            new KbArticle("KB-01", "Política de devoluciones",
                    "Devoluciones gratuitas durante 30 días desde la entrega. El reembolso se emite al método de pago original en 5-7 días hábiles tras recibir el producto.",
                    List.of("devolucion", "reembolso", "devolver", "return", "shipping")),
            new KbArticle("KB-02", "Pedidos retrasados",
                    "Si un pedido supera en más de 5 días la fecha estimada, el cliente puede solicitar reenvío o reembolso completo. Se abre una investigación con el transportista en 24 h.",
                    List.of("retraso", "no ha llegado", "no llega", "envio", "transportista", "shipping")),
            new KbArticle("KB-03", "Cobros duplicados",
                    "Los cobros duplicados se verifican en 24 h. Si se confirman, el importe duplicado se reembolsa automáticamente en 3-5 días hábiles.",
                    List.of("cobro", "duplicado", "cargo", "factura", "billing")),
            new KbArticle("KB-04", "Restablecer acceso a la cuenta",
                    "Usa 'He olvidado mi contraseña' en la pantalla de acceso. Si la cuenta está bloqueada por intentos fallidos, se desbloquea automáticamente en 30 minutos.",
                    List.of("contraseña", "acceso", "login", "bloqueada", "account")),
            new KbArticle("KB-05", "Garantía y productos defectuosos",
                    "Todos los productos tienen 2 años de garantía. Para defectos en los primeros 30 días se ofrece sustitución inmediata; después, reparación en servicio técnico.",
                    List.of("defectuoso", "no enciende", "roto", "garantia", "falla", "technical")),
            new KbArticle("KB-06", "Facturas",
                    "Las facturas se descargan desde Mi cuenta > Pedidos. Para cambiar datos fiscales de una factura emitida se genera una factura rectificativa en 48 h.",
                    List.of("factura", "datos fiscales", "nif", "billing")));

    private final List<Refund> refunds = new CopyOnWriteArrayList<>();

    public Optional<Customer> customer(String id) { return Optional.ofNullable(customers.get(id)); }

    public Optional<Order> order(String id) { return Optional.ofNullable(orders.get(id)); }

    public List<Order> ordersOf(String customerId) {
        return orders.values().stream().filter(o -> o.customerId().equals(customerId))
                .sorted(Comparator.comparing(Order::id)).toList();
    }

    /** Búsqueda léxica sencilla por solapamiento de términos (sustituible por búsqueda vectorial). */
    public List<KbArticle> searchKb(String query, int limit) {
        String q = query.toLowerCase(Locale.ROOT);
        List<Map.Entry<KbArticle, Long>> scored = new ArrayList<>();
        for (KbArticle a : kb) {
            long score = a.tags().stream().filter(q::contains).count()
                    + (q.contains(a.title().toLowerCase(Locale.ROOT)) ? 2 : 0);
            if (score > 0) scored.add(Map.entry(a, score));
        }
        scored.sort(Map.Entry.<KbArticle, Long>comparingByValue().reversed());
        return scored.stream().limit(limit).map(Map.Entry::getKey).toList();
    }

    public Refund createRefund(String orderId, double amountEur, String reason, boolean autoApproved) {
        Refund r = new Refund("RF-" + UUID.randomUUID().toString().substring(0, 8), orderId, amountEur, reason,
                autoApproved ? "APPROVED" : "PENDING_HUMAN_APPROVAL");
        refunds.add(r);
        return r;
    }

    public List<Refund> refunds() { return Collections.unmodifiableList(refunds); }
}

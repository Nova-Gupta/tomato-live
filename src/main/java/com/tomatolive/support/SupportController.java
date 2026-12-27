package com.tomatolive.support;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomatolive.auth.Principal;
import com.tomatolive.orders.Order;
import com.tomatolive.orders.OrderRepository;
import com.tomatolive.orders.OrderStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/support")
public class SupportController {
    public record Ask(@NotBlank @Size(max = 1000) String question, @JsonAlias("orderId") String orderId) {}

    private static final Pattern UUID_IN_TEXT = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final SupportTools tools;
    private final LlmClient llm;
    private final OrderRepository orders;
    private final DelayClassifier delays;

    public SupportController(SupportTools tools, LlmClient llm, OrderRepository orders, DelayClassifier delays) {
        this.tools = tools;
        this.llm = llm;
        this.orders = orders;
        this.delays = delays;
    }

    @PostMapping("/ask")
    public Map<String, Object> ask(@RequestAttribute("principal") Principal who, @Valid @RequestBody Ask body) {
        who.require("customer", "admin");
        String orderId = body.orderId();
        if (orderId == null || orderId.isBlank()) {
            Matcher m = UUID_IN_TEXT.matcher(body.question().toLowerCase(Locale.ROOT));
            orderId = m.find() ? m.group() : latestOrderId(who);
        }
        if (orderId == null) {
            return Map.of("answer", "I could not find any order on your account.", "tools_used", List.of("list_my_orders"),
                    "source", "data");
        }
        // permission check and ground truth, taken before any model is involved
        Map<String, Object> facts = tools.getOrder(who, orderId);
        OrderStatus status = (OrderStatus) facts.get("status");

        LlmClient.Reply reply = llm.configured() ? llm.ask(who, body.question(), orderId) : null;
        if (reply != null && contradicts(reply.text(), status)) reply = null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("answer", reply != null ? reply.text() : template(facts));
        out.put("order_id", orderId);
        out.put("status", status);
        out.put("eta_seconds", facts.get("eta_seconds"));
        out.put("delay_reason", ((DelayClassifier.Delay) facts.get("delay")).reason());
        out.put("tools_used", reply != null ? reply.toolsUsed() : List.of("get_order"));
        out.put("source", reply != null ? "llm" : "data");
        return out;
    }

    /** For operations staff: every open order with its classified delay reason. */
    @GetMapping("/delays")
    public Map<String, Object> delays(@RequestAttribute("principal") Principal who,
                                      @RequestParam(defaultValue = "false") boolean all) {
        who.require("admin");
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> counts = new TreeMap<>();
        for (Order o : orders.open(200)) {
            DelayClassifier.Delay d = delays.classify(o);
            if (!d.late() && !all) continue;
            rows.add(Map.of("order_id", o.id(), "status", o.status(), "delay", d));
            counts.merge(d.reason(), 1, Integer::sum);
        }
        return Map.of("counts", counts, "orders", rows);
    }

    private String latestOrderId(Principal who) {
        List<Order> recent = orders.recentForCustomer(who.id());
        return recent.stream().filter(o -> o.status() != OrderStatus.DELIVERED && o.status() != OrderStatus.CANCELLED)
                .findFirst().or(() -> recent.stream().findFirst()).map(Order::id).orElse(null);
    }

    /** Rejects a model answer that claims a finished state the order is not in. */
    static boolean contradicts(String answer, OrderStatus status) {
        String a = answer.toLowerCase(Locale.ROOT);
        return (status != OrderStatus.DELIVERED && a.matches("(?s).*\\b(has been|was|is) delivered\\b.*"))
                || (status != OrderStatus.CANCELLED && a.matches("(?s).*\\b(has been|was|is) cancell?ed\\b.*"))
                || (status != OrderStatus.PICKED_UP && status != OrderStatus.DELIVERED
                    && a.matches("(?s).*\\b(has been|was|is) picked up\\b.*"));
    }

    private String template(Map<String, Object> facts) {
        DelayClassifier.Delay d = (DelayClassifier.Delay) facts.get("delay");
        StringBuilder s = new StringBuilder("Your order status is " + facts.get("status") + ". " + d.explanation());
        Integer eta = (Integer) facts.get("eta_seconds");
        if (eta != null && eta > 0) s.append(" Estimated delivery in about ").append((eta + 59) / 60).append(" minutes.");
        return s.toString();
    }
}

package com.tomatolive.support;

import com.tomatolive.auth.Principal;
import com.tomatolive.common.ApiException;
import com.tomatolive.orders.Order;
import com.tomatolive.orders.OrderRepository;
import com.tomatolive.orders.OrderService;
import com.tomatolive.tracking.TrackingService;
import org.springframework.stereotype.Service;

import java.util.*;

/** The only way the assistant reads data. Every call is limited to what the caller may see. */
@Service
public class SupportTools {
    private final OrderService service;
    private final OrderRepository orders;
    private final TrackingService tracking;
    private final DelayClassifier delays;

    public SupportTools(OrderService service, OrderRepository orders, TrackingService tracking, DelayClassifier delays) {
        this.service = service;
        this.orders = orders;
        this.tracking = tracking;
        this.delays = delays;
    }

    public List<Map<String, Object>> listMyOrders(Principal who) {
        return orders.recentForCustomer(who.id()).stream().map(o -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("order_id", o.id());
            m.put("status", o.status());
            m.put("placed_at", o.createdAt().toString());
            return m;
        }).toList();
    }

    public Map<String, Object> getOrder(Principal who, String orderId) {
        Order o = service.view(orderId, who);
        Map<String, Object> m = new LinkedHashMap<>(tracking.snapshot(o));
        m.put("total", o.total());
        m.put("delay", delays.classify(o));
        m.put("timeline", orders.events(o.id()).stream().map(e -> e.event() + " at " + e.at()).toList());
        return m;
    }

    public Object call(Principal who, String name, String orderId) {
        return switch (name) {
            case "list_my_orders" -> listMyOrders(who);
            case "get_order" -> getOrder(who, orderId);
            default -> throw ApiException.badRequest("unknown tool");
        };
    }
}

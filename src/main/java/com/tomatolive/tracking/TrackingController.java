package com.tomatolive.tracking;

import com.tomatolive.auth.Principal;
import com.tomatolive.orders.OrderService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class TrackingController {
    private final OrderService orders;
    private final TrackingService tracking;

    public TrackingController(OrderService orders, TrackingService tracking) {
        this.orders = orders;
        this.tracking = tracking;
    }

    @GetMapping(value = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter track(@RequestAttribute("principal") Principal who, @PathVariable String id) {
        who.require("customer", "admin");
        orders.view(id, who);
        return tracking.subscribe(id);
    }
}

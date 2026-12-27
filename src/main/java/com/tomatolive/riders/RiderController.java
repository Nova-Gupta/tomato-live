package com.tomatolive.riders;

import com.tomatolive.auth.Principal;
import com.tomatolive.common.ApiException;
import com.tomatolive.common.Geo;
import com.tomatolive.dispatch.DispatchService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/riders/{id}")
public class RiderController {
    public record Ping(Double lat, Double lng) {}

    private final LocationService locations;
    private final DispatchService dispatch;
    private final ApplicationEventPublisher events;

    public RiderController(LocationService locations, DispatchService dispatch, ApplicationEventPublisher events) {
        this.locations = locations;
        this.dispatch = dispatch;
        this.events = events;
    }

    @PostMapping("/location")
    public Map<String, Object> location(@RequestAttribute("principal") Principal who, @PathVariable String id,
                                        @RequestBody Ping ping) {
        self(who, id);
        Geo.validate(ping.lat(), ping.lng());
        locations.ping(id, new Geo.Point(ping.lat(), ping.lng()));
        events.publishEvent(new RiderLocationUpdated(id));
        return Map.of("ok", true);
    }

    @GetMapping("/offers")
    public Map<String, Object> offers(@RequestAttribute("principal") Principal who, @PathVariable String id) {
        self(who, id);
        return Map.of("offers", dispatch.pendingOffers(id));
    }

    @PostMapping("/offers/{offerId}/accept")
    public Map<String, Object> accept(@RequestAttribute("principal") Principal who, @PathVariable String id,
                                      @PathVariable String offerId) {
        self(who, id);
        String orderId = dispatch.accept(id, offerId);
        return Map.of("offer_id", offerId, "order_id", orderId, "status", "ACCEPTED");
    }

    private void self(Principal who, String riderId) {
        if (who.isAdmin()) return;
        who.require("rider");
        if (!who.id().equals(riderId)) throw ApiException.forbidden();
    }
}

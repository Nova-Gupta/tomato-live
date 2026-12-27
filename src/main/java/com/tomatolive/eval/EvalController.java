package com.tomatolive.eval;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomatolive.auth.JwtService;
import com.tomatolive.auth.UserService;
import com.tomatolive.common.ApiException;
import com.tomatolive.common.Geo;
import com.tomatolive.riders.LocationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Test hook. Returns 404 unless EVAL_ENABLED=true. */
@RestController
public class EvalController {
    public record Near(Double lat, Double lng) {}
    public record Actors(Integer riders, Integer restaurants, Integer customers, Near near,
                         @JsonAlias("riderCapacity") Integer riderCapacity) {}

    private final UserService users;
    private final JwtService jwt;
    private final LocationService locations;
    private final boolean enabled;

    public EvalController(UserService users, JwtService jwt, LocationService locations,
                          @Value("${app.eval-enabled}") boolean enabled) {
        this.users = users;
        this.jwt = jwt;
        this.locations = locations;
        this.enabled = enabled;
    }

    @PostMapping("/api/eval/actors")
    public Map<String, Object> actors(@RequestBody Actors body) {
        if (!enabled) throw ApiException.notFound("Resource");
        if (body.near() == null) throw ApiException.badRequest("near is required");
        Geo.validate(body.near().lat(), body.near().lng());
        int capacity = body.riderCapacity() == null ? 2 : body.riderCapacity();
        if (capacity < 1 || capacity > 10) throw ApiException.badRequest("rider_capacity must be 1 to 10");
        Geo.Point near = new Geo.Point(body.near().lat(), body.near().lng());

        Map<String, Object> out = new LinkedHashMap<>();
        for (var group : List.of(Map.entry("rider", count(body.riders())), Map.entry("restaurant", count(body.restaurants())),
                Map.entry("customer", count(body.customers())))) {
            String role = group.getKey();
            List<Map<String, Object>> list = new ArrayList<>();
            for (int i = 0; i < group.getValue(); i++) {
                Geo.Point at = jitter(near);
                String id = users.create(role, null, null, "eval " + role, at, capacity);
                if (role.equals("rider")) locations.ping(id, at);
                Map<String, Object> actor = new LinkedHashMap<>();
                actor.put("id", id);
                actor.put("token", jwt.issue(id, role));
                if (role.equals("rider")) actor.put("capacity", capacity);
                list.add(actor);
            }
            out.put(role + "s", list);
        }
        return out;
    }

    private int count(Integer n) {
        if (n == null) return 0;
        if (n < 0 || n > 500) throw ApiException.badRequest("counts must be 0 to 500");
        return n;
    }

    /** Within a few hundred metres of the requested point. */
    private Geo.Point jitter(Geo.Point p) {
        var r = ThreadLocalRandom.current();
        return new Geo.Point(p.lat() + r.nextDouble(-0.003, 0.003), p.lng() + r.nextDouble(-0.003, 0.003));
    }
}

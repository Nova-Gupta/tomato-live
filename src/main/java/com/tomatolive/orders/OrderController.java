package com.tomatolive.orders;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomatolive.auth.Principal;
import com.tomatolive.common.ApiException;
import com.tomatolive.common.Geo;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    public record ItemRequest(@NotBlank @Size(max = 200) String name,
                              @JsonAlias("qty") @Min(1) @Max(100) Integer quantity,
                              @DecimalMin("0.01") @DecimalMax("100000") BigDecimal price) {}

    public record Location(Double lat, Double lng) {}

    public record CreateRequest(@JsonAlias("restaurantId") @NotBlank String restaurantId,
                                @NotEmpty @Size(max = 50) List<@Valid @NotNull ItemRequest> items,
                                @JsonAlias({"drop", "dropoff", "delivery_location", "location"}) Location delivery) {}

    public record StatusRequest(@NotBlank String status, @Size(max = 300) String reason) {}

    private static final BigDecimal DEFAULT_PRICE = new BigDecimal("100");

    private final OrderService service;

    public OrderController(OrderService service) { this.service = service; }

    @PostMapping
    public ResponseEntity<Order> create(@RequestAttribute("principal") Principal who,
                                        @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                        @Valid @RequestBody CreateRequest body) {
        who.require("customer");
        if (key == null || key.isBlank() || key.length() > 200) {
            throw ApiException.badRequest("Idempotency-Key header is required (max 200 characters)");
        }
        Geo.Point drop = null;
        if (body.delivery() != null) {
            Geo.validate(body.delivery().lat(), body.delivery().lng());
            drop = new Geo.Point(body.delivery().lat(), body.delivery().lng());
        }
        var items = body.items().stream().map(i -> new OrderService.Item(i.name(),
                i.quantity() == null ? 1 : i.quantity(), i.price() == null ? DEFAULT_PRICE : i.price())).toList();
        var result = service.create(who.id(), key, body.restaurantId(), items, drop);
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(result.order());
    }

    @GetMapping("/{id}")
    public Order get(@RequestAttribute("principal") Principal who, @PathVariable String id) {
        return service.view(id, who);
    }

    @PostMapping("/{id}/status")
    public Order status(@RequestAttribute("principal") Principal who, @PathVariable String id,
                        @Valid @RequestBody StatusRequest body) {
        OrderStatus next;
        try {
            next = OrderStatus.valueOf(body.status().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("unknown status: " + body.status());
        }
        return service.changeStatus(id, next, who, body.reason());
    }
}

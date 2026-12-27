package com.tomatolive.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.ApiException;
import com.tomatolive.orders.Order;
import com.tomatolive.orders.OrderChanged;
import com.tomatolive.orders.OrderRepository;
import com.tomatolive.orders.OrderStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;

@RestController
public class PaymentController {
    private static final long TOLERANCE_SECONDS = 300;

    private final byte[] secret;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final OrderRepository orders;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;

    public PaymentController(@Value("${app.webhook-secret}") String secret, JdbcTemplate db, TransactionTemplate tx,
                             OrderRepository orders, ObjectMapper json, ApplicationEventPublisher events) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.db = db;
        this.tx = tx;
        this.orders = orders;
        this.json = json;
        this.events = events;
    }

    @PostMapping("/api/payments/webhook")
    public Map<String, Object> webhook(@RequestHeader(value = "X-Signature", required = false) String signature,
                                       @RequestBody byte[] raw) throws IOException {
        verify(signature, raw);
        JsonNode body = json.readTree(raw);
        String eventId = body.path("id").asText("");
        String type = body.path("type").asText("");
        String orderId = body.path("data").path("order_id").asText("");
        JsonNode amount = body.path("data").path("amount");
        if (eventId.isEmpty() || type.isEmpty()) throw ApiException.badRequest("id and type are required");
        if (!type.equals("payment.succeeded")) return Map.of("received", true, "ignored", true);
        if (orderId.isEmpty() || !amount.isNumber()) throw ApiException.badRequest("data.order_id and data.amount are required");

        boolean applied = Boolean.TRUE.equals(tx.execute(s -> {
            Order o = orders.lock(orderId);
            if (amount.decimalValue().compareTo(o.total()) != 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AMOUNT_MISMATCH", "amount does not match the order total");
            }
            // the event id is the idempotency key; a redelivery inserts nothing
            if (db.update("INSERT INTO payment_events(id, order_id) VALUES (?,?) ON CONFLICT DO NOTHING", eventId, orderId) == 0) {
                return false;
            }
            if (!o.paymentStatus().equals("PENDING")) return false;
            db.update("UPDATE orders SET payment_status = ? WHERE id = ?",
                    o.status() == OrderStatus.CANCELLED ? "REFUND_DUE" : "PAID", orderId);
            orders.addEvent(orderId, "PAID");
            return true;
        }));
        if (applied) events.publishEvent(new OrderChanged(orderId));
        return Map.of("received", true, "duplicate", !applied);
    }

    private void verify(String header, byte[] raw) {
        String t = null;
        String v1 = null;
        if (header != null) {
            for (String part : header.split(",")) {
                String[] kv = part.trim().split("=", 2);
                if (kv.length == 2 && kv[0].equals("t")) t = kv[1];
                if (kv.length == 2 && kv[0].equals("v1")) v1 = kv[1];
            }
        }
        if (t == null || v1 == null || !t.matches("\\d{1,12}")) throw invalid();
        if (Math.abs(Instant.now().getEpochSecond() - Long.parseLong(t)) > TOLERANCE_SECONDS) throw invalid();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update((t + ".").getBytes(StandardCharsets.UTF_8));
            byte[] expected = HexFormat.of().formatHex(mac.doFinal(raw)).getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(expected, v1.getBytes(StandardCharsets.UTF_8))) throw invalid();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Webhook signature is missing, wrong or expired");
    }
}

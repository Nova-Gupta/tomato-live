import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Run: java simulator/Simulator.java [baseUrl]   (the server needs EVAL_ENABLED=true) */
public class Simulator {
    record Actor(String id, String token) {}
    record Placed(String id, Actor restaurant) {}

    static final double LAT = 12.9716, LNG = 77.5946;
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static String base;
    static String secret = System.getenv().getOrDefault("PAYMENT_WEBHOOK_SECRET", "whsec_aiopen_r2_test");

    public static void main(String[] args) throws Exception {
        base = args.length > 0 ? args[0] : "http://localhost:8080";
        String actors = send("POST", "/api/eval/actors", null,
                "{\"riders\":100,\"restaurants\":20,\"customers\":200,\"near\":{\"lat\":" + LAT + ",\"lng\":" + LNG + "},\"rider_capacity\":2}");
        List<Actor> riders = parse(actors, "riders");
        List<Actor> restaurants = parse(actors, "restaurants");
        List<Actor> customers = parse(actors, "customers");

        ScheduledExecutorService clock = Executors.newScheduledThreadPool(16);
        Map<String, double[]> at = new ConcurrentHashMap<>();
        for (Actor r : riders) {
            at.put(r.id(), new double[]{LAT + jitter(), LNG + jitter()});
            clock.scheduleAtFixedRate(() -> safely(() -> {
                double[] p = at.get(r.id());
                p[0] += jitter() / 20;
                p[1] += jitter() / 20;
                send("POST", "/api/riders/" + r.id() + "/location", r.token(), "{\"lat\":" + p[0] + ",\"lng\":" + p[1] + "}");
            }), ThreadLocalRandom.current().nextInt(5000), 5000, TimeUnit.MILLISECONDS);
        }

        List<Placed> orders = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            Actor c = customers.get(i), rest = restaurants.get(i % restaurants.size());
            String o = send("POST", "/api/orders", c.token(),
                    "{\"restaurant_id\":\"" + rest.id() + "\",\"items\":[{\"name\":\"Thali\",\"quantity\":1,\"price\":150}]}",
                    "Idempotency-Key", UUID.randomUUID().toString());
            String id = field(o, "id");
            pay(id, "150.00");
            status(id, rest, "ACCEPTED");
            status(id, rest, "READY");
            orders.add(new Placed(id, rest));
        }
        System.out.println("Placed " + orders.size() + " orders, riders are moving");

        Set<String> delivered = ConcurrentHashMap.newKeySet();
        Pattern offer = Pattern.compile("\"offer_id\":\"([^\"]+)\",\"order_id\":\"([^\"]+)\"");
        long deadline = System.currentTimeMillis() + 10 * 60_000;
        while (delivered.size() < orders.size() && System.currentTimeMillis() < deadline) {
            for (Actor r : riders) {
                Matcher m = offer.matcher(send("GET", "/api/riders/" + r.id() + "/offers", r.token(), null));
                while (m.find()) {
                    String orderId = m.group(2);
                    send("POST", "/api/riders/" + r.id() + "/offers/" + m.group(1) + "/accept", r.token(), "{}");
                    clock.schedule(() -> safely(() -> status(orderId, r, "PICKED_UP")), 3, TimeUnit.SECONDS);
                    clock.schedule(() -> safely(() -> {
                        status(orderId, r, "DELIVERED");
                        delivered.add(orderId);
                    }), 8, TimeUnit.SECONDS);
                }
            }
            System.out.println("Delivered " + delivered.size() + "/" + orders.size());
            Thread.sleep(2000);
        }
        clock.shutdownNow();
        System.out.println(delivered.size() == orders.size() ? "All orders delivered" : "Timed out");
        System.exit(delivered.size() == orders.size() ? 0 : 1);
    }

    static double jitter() { return ThreadLocalRandom.current().nextDouble(-0.005, 0.005); }

    interface Work { void run() throws Exception; }

    static void safely(Work w) {
        try {
            w.run();
        } catch (Exception e) {
            System.err.println(e.getMessage());
        }
    }

    static void status(String orderId, Actor who, String status) throws Exception {
        send("POST", "/api/orders/" + orderId + "/status", who.token(), "{\"status\":\"" + status + "\"}");
    }

    static void pay(String orderId, String amount) throws Exception {
        String body = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
                + orderId + "\",\"amount\":" + amount + "}}";
        long t = System.currentTimeMillis() / 1000;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((t + "." + body).getBytes(StandardCharsets.UTF_8)));
        send("POST", "/api/payments/webhook", null, body, "X-Signature", "t=" + t + ",v1=" + sig);
    }

    static String send(String method, String path, String token, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) b.header("Authorization", "Bearer " + token);
        if (headers.length == 2) b.header(headers[0], headers[1]);
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() >= 300) throw new IllegalStateException(method + " " + path + " -> " + r.statusCode() + " " + r.body());
        return r.body();
    }

    static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"([^\"]+)\"").matcher(json);
        if (!m.find()) throw new IllegalStateException("missing " + name);
        return m.group(1);
    }

    static List<Actor> parse(String json, String key) {
        int start = json.indexOf("\"" + key + "\":[") + key.length() + 4;
        String section = json.substring(start, json.indexOf(']', start));
        Matcher m = Pattern.compile("\"id\":\"([^\"]+)\",\"token\":\"([^\"]+)\"").matcher(section);
        List<Actor> list = new ArrayList<>();
        while (m.find()) list.add(new Actor(m.group(1), m.group(2)));
        return list;
    }
}

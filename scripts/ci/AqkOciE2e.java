import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Isolated OCI probe. The runner shares its network namespace with one API at a time. */
final class AqkOciE2e extends AqkHttpE2e {
    private final BufferedReader control = new BufferedReader(new InputStreamReader(System.in, UTF_8));
    private final KeyPair next;
    private int status;

    AqkOciE2e() throws Exception {
        var rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(3072);
        next = rsa.generateKeyPair();
    }

    @Override Duration requestTimeout() { return Duration.ofSeconds(40); }

    @Override HttpResponse<String> request(String path, String body, String token) throws Exception {
        status = 0;
        var response = super.request(path, body, token);
        status = response.statusCode();
        return response;
    }

    private void signal(String action) {
        System.out.println("AQK9_" + action);
        System.out.flush();
    }

    private void startImage(String scenario, String service) throws Exception {
        phase = scenario;
        signal("START_" + scenario);
        check("STARTED".equals(control.readLine()));
        ready(() -> true, service, Duration.ofSeconds(150));
        var health = json(request("/q/health", null, null), 200);
        check("UP".equals(health.path("status").textValue()));
        boolean mongo = false;
        for (var item : health.required("checks")) {
            check("UP".equals(item.path("status").textValue()));
            mongo |= item.path("name").asText().toLowerCase(java.util.Locale.ROOT).contains("mongo");
        }
        check(mongo);
        signal("HEALTH_PASS");
    }

    private void finishImage(boolean expectedFailure) throws Exception {
        phase = "log-redaction";
        signal("STOP");
        var log = readLog();
        if (expectedFailure) {
            check(log.contains("Login processing failed"));
            log = log.replace("Login processing failed", "");
        }
        checkLog(log);
        signal("LOG_PASS");
    }

    private String readLog() throws Exception {
        String encoded = control.readLine();
        check(encoded != null && encoded.length() <= 3_000_000);
        String log = new String(Base64.getDecoder().decode(encoded), UTF_8);
        check(!log.contains(Base64.getEncoder().encodeToString(next.getPrivate().getEncoded()).substring(40, 84)));
        return log;
    }

    private void rejectStartup(String scenario, String expected) throws Exception {
        phase = scenario;
        signal("REJECT_" + scenario);
        String log = readLog();
        checkLog(log);
        check(!log.contains("Listening on:") && log.contains(expected));
        signal(scenario + "_PASS");
    }

    private void prepareKeys(Path dir) throws Exception {
        pem(dir.resolve("a.pub"), "PUBLIC", keys.getPublic().getEncoded());
        pem(dir.resolve("a.pem"), "PRIVATE", keys.getPrivate().getEncoded());
        pem(dir.resolve("b.pub"), "PUBLIC", next.getPublic().getEncoded());
        pem(dir.resolve("b.pem"), "PRIVATE", next.getPrivate().getEncoded());
        Files.writeString(dir.resolve("limit.properties"), "app.auth.rate-limit.hmac-key-base64=" + hmac + "\n",
                java.nio.file.StandardOpenOption.CREATE_NEW);
    }

    private String fingerprint(String dimension, String identifier) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(Base64.getDecoder().decode(hmac), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(("v1\0" + dimension + "\0" + identifier).getBytes(UTF_8)));
    }

    private void counters(MongoDatabase db) throws Exception {
        phase = "counters";
        var table = db.getCollection("login_rate_limit_windows");
        var ttl = table.listIndexes().into(new java.util.ArrayList<>()).stream()
                .filter(i -> new Document("expireAt", 1).equals(i.get("key"))).toList();
        check(ttl.size() == 1 && ttl.getFirst().get("expireAfterSeconds", Number.class).longValue() == 0);
        var expected = Map.of(
                "origin:" + fingerprint("origin", "127.0.0.1"), 5L,
                "identity:" + fingerprint("identity", admin.email()), 3L,
                "identity:" + fingerprint("identity", user.email()), 1L);
        check(table.countDocuments() == expected.size());
        var seen = new java.util.HashSet<String>();
        for (var doc : table.find()) {
            check(doc.keySet().equals(java.util.Set.of("_id", "attempts", "expireAt")));
            String[] id = doc.getString("_id").split(":");
            check(id.length == 4 && id[0].equals("v1"));
            String who = id[1] + ":" + id[3];
            check(seen.add(who) && doc.getLong("attempts").equals(expected.get(who)));
            check(doc.getDate("expireAt").getTime() == (Long.parseLong(id[2]) + 1) * 300_000L);
        }
        signal("HMAC_COUNTERS_TTL_PASS");
    }

    private void access(String token, int code) throws Exception {
        var response = request("/users/" + user.id(), null, token);
        if (code == 200) {
            check(json(response, code).equals(JSON.valueToTree(Map.of("id", user.id(), "name", user.role(),
                    "email", user.email()))));
        } else {
            check(response.statusCode() == 401 && response.body().isBlank()
                    && response.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Bearer"));
        }
    }

    private void probe(String run, String service) throws Exception {
        check(run.matches("[1-9][0-9]{0,17}") && service.matches("[a-z][a-z0-9-]*"));
        String database = "api_quarkus_it_e2e_" + run;
        check(database.equals(System.getenv("MONGODB_DATABASE")));
        phase = "isolated-seed";
        try (var client = MongoClients.create(MONGO)) {
            var options = client.getDatabase("admin").runCommand(new Document("getCmdLineOpts", 1));
            check(("/tmp/aqk-e2e-" + run).equals(options.getEmbedded(List.of("parsed", "storage", "dbPath"), String.class)));
            var db = client.getDatabase(database);
            seed(db, run);
            prepareKeys(Path.of("/keys"));
            signal("SEED_PASS");
            rejectStartup("MISSING", "JWT signing private key is not configured");
            rejectStartup("MISMATCH", "JWT signing and verification keys do not match");
            rejectStartup("DUPLICATE", "JWT verification keys must be distinct");

            startImage("PRIMARY", service);
            String first = exercise("AQK9", 65);
            signal("RBAC_PASS");
            phase = "origin-limit";
            login(user.email(), user.password(), 429);
            counters(db);
            // AQK-31: web auth channel is disabled by default and returns 404 before body parsing.
            var disabledWeb = http.send(
                    java.net.http.HttpRequest.newBuilder(java.net.URI.create(BASE + "/auth/web/login"))
                            .timeout(requestTimeout())
                            .header("Content-Type", "text/plain")
                            .POST(java.net.http.HttpRequest.BodyPublishers.ofString("not-json"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            check(disabledWeb.statusCode() == 404);
            checkNoStore(disabledWeb);
            finishImage(false);

            startImage("SWITCH", service);
            access(first, 200);
            String second = authenticate(admin, next);
            access(second, 200);
            sessionLifecycle("AQK9", next, db);
            finishImage(false);

            startImage("RETIRED", service);
            access(first, 401);
            access(second, 200);
            signal("KID_ROTATION_PASS");
            finishImage(false);

            startImage("NO_HMAC", service);
            login(admin.email(), admin.password(), 500);
            finishImage(true);
            signal("NO_HMAC_PASS");

            startImage("STORE", service);
            signal("STOP_MONGO");
            check("OFFLINE".equals(control.readLine()));
            phase = "store-unavailable";
            login(admin.email(), admin.password(), 500);
            finishImage(true);
            signal("STORE_CLOSED_PASS");
        }
        signal("DONE");
    }

    public static void main(String[] args) {
        AqkOciE2e test = null;
        try {
            test = new AqkOciE2e();
            check(args.length == 2);
            test.probe(args[0], args[1]);
        } catch (Exception | LinkageError failure) {
            System.err.println("AQK9_FAIL=" + phase + ":" + failure.getClass().getSimpleName()
                    + ":" + (test == null ? 0 : test.status));
            System.exit(1);
        }
    }
}

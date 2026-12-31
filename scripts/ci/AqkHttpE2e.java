import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import io.quarkus.elytron.security.common.BcryptUtil;
import org.bson.Document;

import java.io.OutputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** CI-only black-box test. Never print HTTP bodies, child output, credentials or exception messages. */
class AqkHttpE2e {
    static final ObjectMapper JSON = new ObjectMapper();
    static final SecureRandom RANDOM = new SecureRandom();
    static final String ISSUER = "https://issuer.example.invalid";
    static final String AUDIENCE = "disposable-api";
    static final String MONGO = "mongodb://aqk-mongo:27017/?directConnection=true&serverSelectionTimeoutMS=3000";
    static final Path RESULT = Path.of("build/e2e-result.json");
    static final String BASE = "http://127.0.0.1:18080";
    static String phase = "preflight";
    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    final KeyPair keys;
    final String hmac = randomValue();
    final Account admin = new Account("ADMIN");
    final Account user = new Account("USER");
    final Account sessionAccount = new Account("USER");
    final String wrong = randomValue();
    final List<String> issuedTokens = new java.util.ArrayList<>();
    final List<String> issuedRefreshTokens = new java.util.ArrayList<>();
    final List<String> temporaryPasswords = new java.util.ArrayList<>();
    final List<String> temporaryEmails = new java.util.ArrayList<>();

    AqkHttpE2e() throws Exception {
        var rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(3072);
        keys = rsa.generateKeyPair();
    }

    record Account(String role, String name, String id, String email, String password) {
        Account(String role) {
            this(role, role, UUID.randomUUID().toString(), UUID.randomUUID() + "@example.invalid", randomValue());
        }

        Account(String role, String id, String email, String password) {
            this(role, role, id, email, password);
        }

        void insert(MongoDatabase db) {
            db.getCollection("users").insertOne(new Document("_id", id).append("name", name)
                    .append("email", email).append("roles", List.of(role)));
            db.getCollection("user_credentials").insertOne(new Document("_id", id)
                    .append("passwordHash", BcryptUtil.bcryptHash(password, 12)));
        }

        @Override public String toString() { return role; }
    }

    static String randomValue() {
        byte[] bytes = new byte[36];
        RANDOM.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    static void check(boolean ok) {
        if (!ok) throw new IllegalStateException();
    }

    static String digest(Path file) throws Exception {
        var md = MessageDigest.getInstance("SHA-256");
        try (var in = new java.security.DigestInputStream(Files.newInputStream(file), md)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(md.digest());
    }

    static String inventoryDigest(Path root) throws Exception {
        var rows = new java.util.TreeMap<String, String>();
        try (var paths = Files.walk(root)) {
            for (var path : paths.toList()) {
                check(!Files.isSymbolicLink(path));
                String relative = root.relativize(path).toString().replace(java.io.File.separatorChar, '/');
                if (Files.isDirectory(path)) {
                    check(List.of("", "app", "lib", "lib/boot", "lib/main", "quarkus").contains(relative));
                    continue;
                }
                check(Files.isRegularFile(path) && relative.matches("[A-Za-z0-9_./+-]+"));
                rows.put("quarkus-app/" + relative, digest(path));
            }
        }
        check(!rows.isEmpty());
        var md = MessageDigest.getInstance("SHA-256");
        rows.forEach((name, hash) -> md.update((hash + "  " + name + "\n").getBytes(US_ASCII)));
        return HexFormat.of().formatHex(md.digest());
    }

    static void checkInventory(Path original, Path extraction, String expected) throws Exception {
        // The packager verified the archive against this independent build tree.
        // Do not let the extraction and its mutable manifest authorize each other.
        check(expected != null && expected.matches("[a-f0-9]{64}"));
        check(inventoryDigest(original).equals(expected));
        check(inventoryDigest(extraction).equals(expected));
    }

    static void checkExtraction(ObjectNode manifest) throws Exception {
        checkInventory(Path.of("build/quarkus-app"), Path.of("build/e2e-app"),
                manifest.path("inventorySha256").textValue());
    }

    static ObjectNode candidate(String run) throws Exception {
        var identity = JSON.readTree(Path.of("template/identity.json").toFile());
        String service = identity.required("serviceName").asText();
        String version = identity.required("projectVersion").asText();
        String name = service + "-" + version + "-jvm";
        Path dir = Path.of("build/artifacts");
        ObjectNode meta = (ObjectNode) JSON.readTree(dir.resolve(name + ".json").toFile());
        String sha = System.getenv("CI_COMMIT_SHA");
        String event = System.getenv("CI_PIPELINE_EVENT");
        String reruns = System.getenv("CI_PIPELINE_RERUNS");
        if (reruns == null || reruns.isEmpty()) reruns = "0";
        boolean validContext = ("push".equals(event) && "main".equals(System.getenv("CI_COMMIT_BRANCH")))
                || ("tag".equals(event) && ("refs/tags/v" + version).equals(System.getenv("CI_COMMIT_REF")));
        check(sha.matches("[a-f0-9]{40}") && sha.equals(meta.required("commitSha").textValue())
                && validContext && event.equals(meta.path("event").textValue()) && meta.path("dirty").isBoolean()
                && !meta.path("dirty").booleanValue() && meta.path("schemaVersion").asInt() == 1
                && meta.path("pipelineNumber").isIntegralNumber() && run.equals(meta.path("pipelineNumber").asText())
                && meta.path("pipelineReruns").isIntegralNumber() && reruns.equals(meta.path("pipelineReruns").asText())
                && service.equals(meta.path("serviceName").textValue()) && version.equals(meta.path("projectVersion").textValue())
                && "jvm-fast-jar".equals(meta.path("artifactType").textValue())
                && (name + ".tar.gz").equals(meta.path("fileName").textValue()));
        String hash = digest(dir.resolve(name + ".tar.gz"));
        check(hash.equals(meta.path("sha256").textValue())
                && Files.readString(dir.resolve(name + ".tar.gz.sha256")).equals(hash + "  " + name + ".tar.gz\n"));
        checkExtraction(meta);
        return meta;
    }

    void seed(MongoDatabase db, String run) {
        check(db.getName().equals("api_quarkus_it_e2e_" + run));
        for (String table : List.of("users", "user_credentials", "login_rate_limit_windows", "admin_bootstrap", "auth_sessions")) {
            check(db.getCollection(table).countDocuments() == 0);
        }
        for (String migration : List.of("V001__users_email_unique", "V002__user_credentials", "V003__auth_sessions", "V004__auth_sessions_user_index", "V005__feature_modules", "V006__i18n_messages", "V007__auth_sessions_channel", "V008__users_admin_indexes")) {
            check(db.getCollection("schema_migrations").countDocuments(new Document("_id", migration)) == 1);
        }
        admin.insert(db);
        user.insert(db);
        sessionAccount.insert(db);
    }

    static String pem(Path path, String type, byte[] key) throws Exception {
        String data = Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(key);
        Files.writeString(path, "-----BEGIN " + type + " KEY-----\n" + data + "\n-----END " + type + " KEY-----\n",
                StandardOpenOption.CREATE_NEW);
        return path.toString();
    }

    Process start(Path tmp, Path log, String database) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var process = new ProcessBuilder(java, "-jar", Path.of("build/e2e-app/quarkus-run.jar").toAbsolutePath().toString());
        process.directory(tmp.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        var env = process.environment();
        env.clear();
        env.put("QUARKUS_PROFILE", "prod");
        env.put("QUARKUS_HTTP_HOST", "127.0.0.1");
        env.put("QUARKUS_HTTP_PORT", "18080");
        env.put("MONGODB_URI", MONGO);
        env.put("MONGODB_DATABASE", database);
        env.put("JWT_ISSUER", ISSUER);
        env.put("JWT_AUDIENCE", AUDIENCE);
        env.put("JWT_PUBLIC_KEY_LOCATION", pem(tmp.resolve("verify.pem"), "PUBLIC", keys.getPublic().getEncoded()));
        env.put("APP_AUTH_JWT_PRIVATE_KEY_PATH", pem(tmp.resolve("sign.pem"), "PRIVATE", keys.getPrivate().getEncoded()));
        env.put("APP_AUTH_RATE_LIMIT_HMAC_KEY_BASE64", hmac);
        env.put("APP_AUTH_RATE_LIMIT_IDENTITY_MAX_ATTEMPTS", "2");
        env.put("APP_AUTH_RATE_LIMIT_IDENTITY_WINDOW_SECONDS", "300");
        env.put("APP_AUTH_SESSIONS_ENABLED", "true");
        env.put("APP_AUTH_WEB_ENABLED", "true");
        env.put("APP_AUTH_WEB_ALLOWED_ORIGINS", "https://web.example.invalid");
        env.put("APP_AUTH_WEB_COOKIE_PATH", "/api/auth/web");
        env.put("QUARKUS_HTTP_CORS_ORIGINS", "https://web.example.invalid");
        // Raise only write buckets so multi-phase E2E setup stays under 60s write quotas;
        // read:ip keeps the production default (300/60s) verified by globalHttpRateLimit().
        env.put("APP_HTTP_RATE_LIMIT_WRITE_USER_MAX_REQUESTS", "120");
        env.put("APP_HTTP_RATE_LIMIT_WRITE_IP_MAX_REQUESTS", "250");
        return process.start();
    }

    Duration requestTimeout() { return Duration.ofSeconds(8); }

    HttpResponse<String> request(String path, String body, String token) throws Exception {
        return sendMethod(body != null ? "POST" : "GET", path, body, token);
    }

    HttpResponse<String> sendMethod(String method, String path, String body, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(BASE + path)).timeout(requestTimeout())
                .header("Accept", "application/json");
        var publisher = body != null ? HttpRequest.BodyPublishers.ofString(body) : HttpRequest.BodyPublishers.noBody();
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, publisher);
        if (token != null) builder.header("Authorization", "Bearer " + token);
        var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        check(response.headers().allValues("Set-Cookie").isEmpty());
        if (path.startsWith("/auth/sessions") || path.startsWith("/auth/password")) {
            if (response.statusCode() == 401 && response.body().contains("SESSION_REVOKED")) {
                checkNoStore(response);
            } else {
                checkPrivateNoStore(response);
            }
        } else if (path.startsWith("/auth/")) {
            checkNoStore(response);
        }
        return response;
    }

    static JsonNode json(HttpResponse<String> response, int code) throws Exception {
        check(response.statusCode() == code && response.headers().firstValue("Content-Type")
                .orElse("").startsWith("application/json"));
        return JSON.readTree(response.body());
    }

    void ready(BooleanSupplier alive, String service, Duration timeout) throws Exception {
        long end = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < end && alive.getAsBoolean()) {
            try {
                var response = request("/q/health/ready", null, null);
                if (response.statusCode() != 503) {
                    var health = json(response, 200);
                    check("UP".equals(health.path("status").textValue()));
                    boolean mongo = false;
                    for (var item : health.path("checks")) {
                        check("UP".equals(item.path("status").textValue()));
                        mongo |= item.path("name").asText().toLowerCase(java.util.Locale.ROOT).contains("mongo");
                    }
                    check(mongo);
                    var status = json(request("/status", null, null), 200);
                    check(status.equals(JSON.valueToTree(Map.of("name", service, "status", "UP"))));
                    return;
                }
            } catch (ConnectException starting) {
                // Wait for this child only, with a bounded deadline.
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException();
    }

    JsonNode login(String email, String password, int code) throws Exception {
        var body = JSON.writeValueAsString(Map.of("email", email, "password", password));
        var response = request("/auth/login", body, null);
        var result = json(response, code);
        var headers = response.headers();
        check(headers.allValues("Cache-Control").equals(List.of("no-store"))
                && headers.allValues("Pragma").equals(List.of("no-cache")));
        var retry = headers.allValues("Retry-After");
        if (code == 429) {
            check(retry.size() == 1 && retry.getFirst().matches("[1-9][0-9]{0,2}")
                    && Integer.parseInt(retry.getFirst()) <= 300);
        } else {
            check(retry.isEmpty());
        }
        if (code != 200) {
            String title = switch (code) {
                case 400 -> "Bad Request";
                case 401 -> "Unauthorized";
                case 429 -> "Too Many Requests";
                case 500 -> "Internal Server Error";
                default -> throw new IllegalStateException();
            };
            String detail = switch (code) {
                case 400 -> "Invalid login request";
                case 401 -> "Invalid credentials";
                case 500 -> "Login processing failed";
                default -> "Too many login attempts";
            };
            check(result.equals(JSON.valueToTree(Map.of("title", title, "status", code, "detail", detail))));
        }
        return result;
    }

    static boolean single(JsonNode value, String expected) {
        return expected.equals(value.textValue()) ||
                (value.isArray() && value.size() == 1 && expected.equals(value.get(0).textValue()));
    }

    // Validates the opaque refresh material of a login or rotation response:
    // 256-bit Base64 URL value, sliding idle deadline and fixed session deadline.
    void checkRefreshMaterial(JsonNode body) {
        String refresh = body.required("refreshToken").textValue();
        check(refresh.matches("[A-Za-z0-9_-]{43}"));
        issuedRefreshTokens.add(refresh);
        Instant effective = Instant.parse(body.required("refreshTokenExpiresAt").textValue());
        Instant absolute = Instant.parse(body.required("sessionExpiresAt").textValue());
        check(effective.equals(Instant.ofEpochMilli(effective.toEpochMilli())));
        check(absolute.equals(Instant.ofEpochMilli(absolute.toEpochMilli())));
        check(!effective.isAfter(absolute));
        check(Math.abs(effective.getEpochSecond() - Instant.now().getEpochSecond() - 604800) <= 300);
        long sessionNow = Instant.now().getEpochSecond();
        check(absolute.getEpochSecond() >= sessionNow + 2592000 - 300
                && absolute.getEpochSecond() <= sessionNow + 2592000 + 300);
    }

    static void checkNoStore(HttpResponse<String> response) {
        var headers = response.headers();
        check(headers.allValues("Cache-Control").equals(List.of("no-store"))
                && headers.allValues("Pragma").equals(List.of("no-cache")));
    }

    static void checkPrivateNoStore(HttpResponse<String> response) {
        var headers = response.headers();
        check(headers.allValues("Cache-Control").equals(List.of("private, no-store"))
                && headers.allValues("Pragma").equals(List.of("no-cache")));
    }

    static void errorBody(HttpResponse<String> response, int code, String title, String detail) throws Exception {
        check(response.statusCode() == code);
        check(json(response, code).equals(JSON.valueToTree(Map.of("title", title, "status", code, "detail", detail))));
    }

    static void sessionRevoked(HttpResponse<String> response) throws Exception {
        check(response.statusCode() == 401);
        var headers = response.headers();
        check(headers.allValues("WWW-Authenticate").equals(List.of("Bearer error=\"invalid_token\""))
                && headers.allValues("Cache-Control").equals(List.of("no-store"))
                && headers.allValues("Pragma").equals(List.of("no-cache")));
        check(json(response, 401).equals(JSON.valueToTree(Map.of(
                "title", "Unauthorized",
                "status", 401,
                "code", "SESSION_REVOKED",
                "detail", "Session is no longer active"))));
    }

    static void resetDisposableLimiter(MongoDatabase db, String prefix) {
        if ("AQK8".equals(prefix)) {
            db.getCollection("login_rate_limit_windows").deleteMany(new Document());
        }
    }

    // Compare both wire deadlines with the actual BSON dates, including milliseconds.
    static void verifyDeadlines(MongoDatabase db, String sessionId, JsonNode body) {
        var stored = db.getCollection("auth_sessions").find(new Document("_id", sessionId)).first();
        check(stored != null);
        Instant absolute = stored.getDate("absoluteExpiresAt").toInstant();
        Instant idle = stored.getDate("idleExpiresAt").toInstant();
        check(absolute.toString().equals(body.required("sessionExpiresAt").textValue()));
        check((idle.isBefore(absolute) ? idle : absolute).toString()
                .equals(body.required("refreshTokenExpiresAt").textValue()));
    }

    // Session lifecycle for a dedicated account: identity
    // restoration, rotation, reuse containment, revocation and logout.
    void sessionLifecycle(String prefix, KeyPair signer, MongoDatabase db) throws Exception {
        phase = "session-openapi";
        var schema = json(request("/q/openapi?format=json", null, null), 200);
        var paths = schema.required("paths");
        for (String route : List.of("login", "refresh", "logout", "session")) {
            var operation = paths.required("/auth/" + route).required(route.equals("session") ? "get" : "post");
            check(operation.required("responses").has(route.equals("logout") ? "204" : "200"));
        }
        var fields = schema.required("components").required("schemas")
                .required("PersistedLoginResponse").required("properties");
        for (String field : List.of("refreshToken", "refreshTokenExpiresAt", "sessionExpiresAt")) {
            check(fields.has(field));
        }

        phase = "session-login";
        var loginBody = login(sessionAccount.email(), sessionAccount.password(), 200);
        String jwt = verifyLogin(sessionAccount, signer, loginBody);
        String fixedDeadline = loginBody.required("sessionExpiresAt").textValue();
        Instant initialIdle = Instant.parse(loginBody.required("refreshTokenExpiresAt").textValue());
        check(initialIdle.equals(Instant.parse(fixedDeadline).minusSeconds(2592000 - 604800)));
        String refresh1 = issuedRefreshTokens.getLast();

        phase = "session-identity";
        var identity = json(request("/auth/session", null, jwt), 200);
        check(identity.size() == 6 && fixedDeadline.equals(identity.required("expiresAt").textValue())
                && "MOBILE".equals(identity.required("channel").textValue())
                && identity.required("idleTimeoutSeconds").longValue() == 604800L
                && initialIdle.toString().equals(identity.required("idleExpiresAt").textValue()));
        check(identity.path("user").equals(JSON.valueToTree(Map.of("id", sessionAccount.id(), "name", "USER",
                "email", sessionAccount.email(), "roles", List.of("USER")))));
        String sessionId = identity.path("sessionId").textValue();
        verifyDeadlines(db, sessionId, loginBody);
        check(sessionId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
        check(Instant.parse(identity.path("expiresAt").textValue()).getEpochSecond()
                >= Instant.now().getEpochSecond() + 2592000 - 300);
        // The access token binds the session through its sid claim.
        String[] parts = jwt.split("\\.", -1);
        var claims = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
        check(sessionId.equals(claims.path("sid").textValue()));

        phase = "session-anonymous";
        var anonymousSession = request("/auth/session", null, null);
        check(anonymousSession.statusCode() == 401 && anonymousSession.body().isBlank());
        var anonymousLogout = request("/auth/logout", "", null);
        check(anonymousLogout.statusCode() == 401 && anonymousLogout.body().isBlank());

        phase = "session-rotation";
        var rotationBody = JSON.writeValueAsString(Map.of("refreshToken", refresh1));
        var rotatedResponse = request("/auth/refresh", rotationBody, null);
        var rotated = json(rotatedResponse, 200);
        check(rotated.size() == 7 && !rotated.required("accessToken").textValue().equals(jwt));
        String refresh2 = rotated.required("refreshToken").textValue();
        check(!refresh2.equals(refresh1) && refresh2.matches("[A-Za-z0-9_-]{43}"));
        checkRefreshMaterial(rotated);
        verifyDeadlines(db, sessionId, rotated);
        check(fixedDeadline.equals(rotated.required("sessionExpiresAt").textValue()));
        check(!Instant.parse(rotated.required("refreshTokenExpiresAt").textValue()).isBefore(initialIdle));
        String rotatedJwt = rotated.required("accessToken").textValue();
        issuedTokens.add(rotatedJwt);
        String[] rotatedParts = rotatedJwt.split("\\.", -1);
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(signer.getPublic());
        verifier.update((rotatedParts[0] + "." + rotatedParts[1]).getBytes(US_ASCII));
        check(verifier.verify(Base64.getUrlDecoder().decode(rotatedParts[2])));
        var rotatedClaims = JSON.readTree(Base64.getUrlDecoder().decode(rotatedParts[1]));
        check(sessionId.equals(rotatedClaims.path("sid").textValue())
                && sessionAccount.id().equals(rotatedClaims.path("sub").textValue()));

        phase = "session-reuse";
        // Presenting the rotated token is rejected generically and revokes
        // the whole session as containment.
        var reuseResponse = request("/auth/refresh", rotationBody, null);
        errorBody(reuseResponse, 401, "Unauthorized", "Invalid refresh token");
        errorBody(request("/auth/refresh", JSON.writeValueAsString(Map.of("refreshToken", refresh2)), null),
                401, "Unauthorized", "Invalid refresh token");

        sessionRevoked(request("/auth/session", null, rotatedJwt));

        // Prove logout independently of replay containment using an active session.
        phase = "session-logout";
        String activeJwt = authenticate(sessionAccount, signer);
        String activeRefresh = issuedRefreshTokens.getLast();
        var active = json(request("/auth/session", null, activeJwt), 200);
        check(!sessionId.equals(active.required("sessionId").textValue()));
        var logout = request("/auth/logout", "", activeJwt);
        check(logout.statusCode() == 204);
        // Logout is idempotent for an already revoked session.
        var logoutAgain = request("/auth/logout", "", activeJwt);
        check(logoutAgain.statusCode() == 204);

        phase = "session-after-logout";
        sessionRevoked(request("/auth/session", null, activeJwt));
        errorBody(request("/auth/refresh", JSON.writeValueAsString(Map.of("refreshToken", activeRefresh)), null),
                401, "Unauthorized", "Invalid refresh token");

        // AQK-26: revoked sessions are rejected with 401 SESSION_REVOKED before RBAC (403) and profile resources.
        sessionRevoked(request("/users/" + sessionAccount.id(), null, activeJwt));
        sessionRevoked(sendMethod("GET", "/profile/me", null, activeJwt));
        sessionRevoked(sendMethod("PUT", "/profile/me", JSON.writeValueAsString(Map.of("name", "Blocked")), activeJwt));
        sessionRevoked(sendMethod("GET", "/auth/sessions", null, activeJwt));
        sessionRevoked(sendMethod("DELETE", "/auth/sessions", null, activeJwt));
        sessionRevoked(sendMethod("PUT", "/auth/password",
                JSON.writeValueAsString(Map.of("currentPassword", sessionAccount.password(), "newPassword", "Blocked-Pass-123456")),
                activeJwt));
        // Confirm the rejected PUT /profile/me did not modify the stored user name.
        var storedUser = db.getCollection("users").find(new Document("_id", sessionAccount.id())).first();
        check(storedUser != null && "USER".equals(storedUser.getString("name")));
        // Public routes remain accessible even if a client sends a stale Bearer token.
        check(request("/status", null, activeJwt).statusCode() == 200);

        phase = "session-malformed";
        errorBody(request("/auth/refresh", JSON.writeValueAsString(Map.of("refreshToken", "short")), null),
                400, "Bad Request", "Invalid refresh request");
        errorBody(request("/auth/refresh", "{}", null), 400, "Bad Request", "Invalid refresh request");

        // AQK-13: active sessions management and authenticated password change.
        // The standalone AQK8 run uses identity maxAttempts=2 to verify 429 in
        // exercise() and already asserted persisted counters before entering
        // sessionLifecycle(). Reset only the disposable limiter collection here
        // so each management/password phase stays within its own 2-attempt budget.
        phase = "session-management";
        resetDisposableLimiter(db, prefix);
        String firstJwt = authenticate(sessionAccount, signer);
        String secondJwt = authenticate(sessionAccount, signer);
        String secondSid = json(request("/auth/session", null, secondJwt), 200).required("sessionId").textValue();
        var listBody = json(sendMethod("GET", "/auth/sessions", null, firstJwt), 200);
        check(listBody.required("sessions").size() == 2);
        for (var entry : listBody.required("sessions")) {
            check("MOBILE".equals(entry.required("channel").textValue()));
        }
        errorBody(sendMethod("DELETE", "/auth/sessions?includeCurrent=invalid", null, firstJwt),
                400, "Bad Request", "Invalid includeCurrent parameter");
        check(sendMethod("DELETE", "/auth/sessions/" + secondSid, null, firstJwt).statusCode() == 204);
        check(sendMethod("DELETE", "/auth/sessions/" + secondSid, null, firstJwt).statusCode() == 204);
        check(json(sendMethod("GET", "/auth/sessions", null, firstJwt), 200).required("sessions").size() == 1);

        phase = "password-change";
        resetDisposableLimiter(db, prefix);
        // Attempt 1/2: open an extra session to confirm revocation after password change.
        String extraJwt = authenticate(sessionAccount, signer);
        String extraRefresh = issuedRefreshTokens.getLast();
        String newPassword = "New-Session-Password-" + java.util.UUID.randomUUID();
        temporaryPasswords.add(newPassword);
        // Policy violations must fail with 400 without consuming the shared rate-limit quota.
        String weakPayload = JSON.writeValueAsString(Map.of(
                "currentPassword", sessionAccount.password(), "newPassword", "short"));
        errorBody(sendMethod("PUT", "/auth/password", weakPayload, firstJwt),
                400, "Bad Request", "Invalid password");
        // Attempt 2/2: wrong current password consumes the second slot.
        String badCurrentPayload = JSON.writeValueAsString(Map.of(
                "currentPassword", wrong, "newPassword", newPassword));
        errorBody(sendMethod("PUT", "/auth/password", badCurrentPayload, firstJwt),
                401, "Unauthorized", "Invalid credentials");
        String changePayload = JSON.writeValueAsString(Map.of(
                "currentPassword", sessionAccount.password(), "newPassword", newPassword));
        if ("AQK8".equals(prefix)) {
            // Confirm the shared limiter blocks the 3rd attempt with 429 + Retry-After.
            var limited = sendMethod("PUT", "/auth/password", changePayload, firstJwt);
            errorBody(limited, 429, "Too Many Requests", "Too many login attempts");
            var retry = limited.headers().allValues("Retry-After");
            check(retry.size() == 1 && retry.getFirst().matches("[1-9][0-9]{0,2}")
                    && Integer.parseInt(retry.getFirst()) <= 300);
        }
        resetDisposableLimiter(db, prefix);
        // Attempt 1/2 in the new budget: update password and revoke other active sessions.
        check(sendMethod("PUT", "/auth/password", changePayload, firstJwt).statusCode() == 204);
        sessionRevoked(request("/auth/session", null, extraJwt));
        errorBody(request("/auth/refresh", JSON.writeValueAsString(Map.of("refreshToken", extraRefresh)), null),
                401, "Unauthorized", "Invalid refresh token");
        check(request("/auth/session", null, firstJwt).statusCode() == 200);
        // Reset before the new-password login + restore pair so they run cleanly as 1/2 and 2/2.
        resetDisposableLimiter(db, prefix);
        Account updatedAccount = new Account(sessionAccount.role(), sessionAccount.id(),
                sessionAccount.email(), newPassword);
        verifyLogin(updatedAccount, signer, login(updatedAccount.email(), updatedAccount.password(), 200));
        String restorePayload = JSON.writeValueAsString(Map.of(
                "currentPassword", newPassword, "newPassword", sessionAccount.password()));
        check(sendMethod("PUT", "/auth/password", restorePayload, firstJwt).statusCode() == 204);

        // AQK-22: avatar mutation rate limiting in prod (default 10/900s per account, fallback HMAC key).
        phase = "avatar-rate-limit";
        var avatarWindows = db.getCollection("avatar_rate_limit_windows");
        avatarWindows.deleteMany(new Document());
        long avatarRemaining = 900 - Instant.now().getEpochSecond() % 900;
        if (avatarRemaining <= 10) Thread.sleep((avatarRemaining + 1) * 1000);
        for (int i = 0; i < 10; i++) {
            check(sendMethod("DELETE", "/profile/me/avatar", null, firstJwt).statusCode() == 204);
        }
        var avatarLimited = sendMethod("DELETE", "/profile/me/avatar", null, firstJwt);
        errorBody(avatarLimited, 429, "Too Many Requests", "Too many avatar change attempts");
        check("private, no-store".equals(avatarLimited.headers().firstValue("Cache-Control").orElse("")));
        check("no-cache".equals(avatarLimited.headers().firstValue("Pragma").orElse("")));
        var avatarRetry = avatarLimited.headers().allValues("Retry-After");
        check(avatarRetry.size() == 1 && avatarRetry.getFirst().matches("[1-9][0-9]{0,2}")
                && Integer.parseInt(avatarRetry.getFirst()) <= 900);
        // Profile reads remain independent while avatar mutations are throttled.
        check(sessionAccount.id().equals(json(sendMethod("GET", "/profile/me", null, firstJwt), 200)
                .required("id").textValue()));
        var avatarDocs = avatarWindows.find().into(new java.util.ArrayList<>());
        check(avatarDocs.size() == 2);
        boolean sawUserBucket = false;
        boolean sawOriginBucket = false;
        for (Document doc : avatarDocs) {
            String id = doc.getString("_id");
            check(id != null && !id.contains(sessionAccount.id()) && !id.contains("127.0.0.1")
                    && ((Number) doc.get("attempts")).longValue() == 11L && doc.getDate("expireAt") != null);
            if (id.startsWith("avatar-v1:user:")) sawUserBucket = true;
            if (id.startsWith("avatar-v1:origin:")) sawOriginBucket = true;
        }
        check(sawUserBucket && sawOriginBucket);
        boolean hasAvatarTtl = false;
        for (Document idx : avatarWindows.listIndexes()) {
            Document key = idx.get("key", Document.class);
            Number ttl = idx.get("expireAfterSeconds", Number.class);
            if (key != null && Integer.valueOf(1).equals(key.get("expireAt")) && ttl != null && ttl.longValue() == 0L) {
                hasAvatarTtl = true;
            }
        }
        check(hasAvatarTtl);

        check(sendMethod("DELETE", "/auth/sessions?includeCurrent=true", null, firstJwt).statusCode() == 204);
        sessionRevoked(request("/auth/session", null, firstJwt));

        System.out.println(prefix + "_HTTP_SESSIONS=PASS");
    }

    // AQK-28: dynamic menu, Home summaries, real-time access control and ADMIN catalog CRUD.
    void appModulesLifecycle(String prefix, KeyPair signer, MongoDatabase db) throws Exception {
        phase = "app-modules";
        resetDisposableLimiter(db, prefix);
        String adminJwt = authenticate(admin, signer);
        String userJwt = authenticate(user, signer);

        // AQK-30: verify prod auto-seeding populated system keys and protects them from deletion.
        var seededKey = json(sendMethod("GET", "/admin/i18n/error.session.revoked", null, adminJwt), 200);
        check(seededKey.path("system").asBoolean()
                && "A sessão não está mais ativa".equals(seededKey.path("translations").path("pt-BR").asText()));
        check(sendMethod("DELETE", "/admin/i18n/error.session.revoked", null, adminJwt).statusCode() == 409);

        // AQK-30: seed centralized dictionary keys before creating groups/features.
        var i18nKeys = Map.of(
                "group.daily.title", Map.of("en", "Daily", "pt-BR", "Dia a dia"),
                "group.daily.desc", Map.of("en", "Daily routine", "pt-BR", "Rotina"),
                "feature.tasks.title", Map.of("en", "Tasks", "pt-BR", "Tarefas"),
                "feature.tasks.desc", Map.of("en", "Daily tasks", "pt-BR", "Rotina diaria"),
                "feature.tasks.action", Map.of("en", "View all", "pt-BR", "Ver tudo"),
                "feature.reports.title", Map.of("en", "Reports", "pt-BR", "Relatorios"),
                "feature.reports.desc", Map.of("en", "KPIs", "pt-BR", "Indicadores"),
                "feature.reports.action", Map.of("en", "Details", "pt-BR", "Detalhes"));
        for (var entry : i18nKeys.entrySet()) {
            check(sendMethod("PUT", "/admin/i18n/" + entry.getKey(),
                    JSON.writeValueAsString(Map.of("translations", entry.getValue())),
                    adminJwt).statusCode() == 200);
        }

        // USER cannot administer feature catalog or i18n dictionary.
        check(sendMethod("PUT", "/admin/feature-groups/daily",
                JSON.writeValueAsString(Map.of("titleKey", "group.daily.title", "order", 1, "enabled", true)),
                userJwt).statusCode() == 403);
        check(sendMethod("GET", "/admin/i18n", null, userJwt).statusCode() == 403);

        check(sendMethod("PUT", "/admin/feature-groups/daily",
                JSON.writeValueAsString(Map.of("titleKey", "group.daily.title", "descriptionKey", "group.daily.desc", "order", 1, "enabled", true)),
                adminJwt).statusCode() == 200);
        check(sendMethod("PUT", "/admin/features/tasks",
                JSON.writeValueAsString(Map.ofEntries(
                        Map.entry("groupId", "daily"), Map.entry("titleKey", "feature.tasks.title"),
                        Map.entry("descriptionKey", "feature.tasks.desc"), Map.entry("icon", "tasks"),
                        Map.entry("order", 1), Map.entry("enabled", true),
                        Map.entry("minAppVersion", "1.2.0"), Map.entry("showOnHome", true),
                        Map.entry("homeOrder", 1), Map.entry("homeActionLabelKey", "feature.tasks.action"),
                        Map.entry("accessMode", "ALL_AUTHENTICATED"))),
                adminJwt).statusCode() == 200);
        check(sendMethod("PUT", "/admin/features/reports",
                JSON.writeValueAsString(Map.ofEntries(
                        Map.entry("groupId", "daily"), Map.entry("titleKey", "feature.reports.title"),
                        Map.entry("descriptionKey", "feature.reports.desc"), Map.entry("icon", "chart"),
                        Map.entry("order", 2), Map.entry("enabled", true),
                        Map.entry("minAppVersion", "1.2.0"), Map.entry("showOnHome", true),
                        Map.entry("homeOrder", 2), Map.entry("homeActionLabelKey", "feature.reports.action"),
                        Map.entry("accessMode", "RESTRICTED"))),
                adminJwt).statusCode() == 200);
        check(sendMethod("PUT", "/admin/features/tasks/summaries/" + user.id(),
                JSON.writeValueAsString(Map.of(
                        "schemaVersion", 1, "badgeCount", 3, "badgeTone", "primary",
                        "summary", Map.of("todayCount", 3))),
                adminJwt).statusCode() == 200);

        var menuResp = sendMethod("GET", "/app/menu", null, userJwt);
        check("private, no-store".equals(menuResp.headers().firstValue("Cache-Control").orElse("")));
        check("en".equals(menuResp.headers().firstValue("Content-Language").orElse("")));
        check(menuResp.headers().firstValue("Vary").orElse("").toLowerCase().contains("accept-language"));
        var menu = json(menuResp, 200);
        check(menu.required("groups").size() == 1
                && "Daily".equals(menu.required("groups").get(0).required("title").textValue())
                && menu.required("groups").get(0).required("items").size() == 1
                && "tasks".equals(menu.required("groups").get(0).required("items").get(0).required("featureId").textValue())
                && "Tasks".equals(menu.required("groups").get(0).required("items").get(0).required("title").textValue()));

        var ptMenuReq = HttpRequest.newBuilder(URI.create(BASE + "/app/menu")).timeout(requestTimeout())
                .header("Accept", "application/json")
                .header("Accept-Language", "pt-BR")
                .header("Authorization", "Bearer " + userJwt)
                .GET().build();
        var ptMenuResp = http.send(ptMenuReq, HttpResponse.BodyHandlers.ofString());
        check("pt-BR".equals(ptMenuResp.headers().firstValue("Content-Language").orElse("")));
        check(ptMenuResp.headers().firstValue("Vary").orElse("").toLowerCase().contains("accept-language"));
        var ptMenu = json(ptMenuResp, 200);
        check("Dia a dia".equals(ptMenu.required("groups").get(0).required("title").textValue())
                && "Tarefas".equals(ptMenu.required("groups").get(0).required("items").get(0).required("title").textValue()));

        // AQK-30: live edit invalidates in-memory translation cache immediately.
        check(sendMethod("PUT", "/admin/i18n/group.daily.title",
                JSON.writeValueAsString(Map.of("translations", Map.of("en", "Daily", "pt-BR", "Rotina diária"))),
                adminJwt).statusCode() == 200);
        var ptMenuUpdated = json(http.send(ptMenuReq, HttpResponse.BodyHandlers.ofString()), 200);
        check("Rotina diária".equals(ptMenuUpdated.required("groups").get(0).required("title").textValue()));

        var deniedPtReq = HttpRequest.newBuilder(URI.create(BASE + "/app/home/reports")).timeout(requestTimeout())
                .header("Accept", "application/json")
                .header("Accept-Language", "pt-BR")
                .header("Authorization", "Bearer " + userJwt)
                .GET().build();
        var deniedPtResp = http.send(deniedPtReq, HttpResponse.BodyHandlers.ofString());
        check("pt-BR".equals(deniedPtResp.headers().firstValue("Content-Language").orElse("")));
        var deniedPtBody = json(deniedPtResp, 403);
        check("FEATURE_ACCESS_DENIED".equals(deniedPtBody.path("code").asText())
                && "Acesso a esta funcionalidade não permitido".equals(deniedPtBody.path("detail").asText()));

        check(sendMethod("PUT", "/admin/users/" + user.id() + "/features/reports", "", adminJwt).statusCode() == 200);
        var home = json(sendMethod("GET", "/app/home", null, userJwt), 200);
        check(home.required("widgets").size() == 1
                && "tasks".equals(home.required("widgets").get(0).required("featureId").textValue())
                && "OK".equals(home.required("widgets").get(0).required("status").textValue()));

        var singleEmpty = json(sendMethod("GET", "/app/home/reports", null, userJwt), 200);
        check("OK".equals(singleEmpty.required("status").textValue()) && singleEmpty.path("summary").isNull());

        check(sendMethod("PUT", "/admin/feature-groups/daily",
                JSON.writeValueAsString(Map.of("titleKey", "group.daily.title", "descriptionKey", "group.daily.desc", "order", 1, "enabled", false)),
                adminJwt).statusCode() == 200);
        var disabled = sendMethod("GET", "/app/home/reports", null, userJwt);
        check(json(disabled, 403).path("code").asText().equals("FEATURE_DISABLED"));

        // AQK-32: verify GET /admin/feature-groups, /admin/features, /admin/users/{id}/features,
        // /admin/features/{id}/users, /admin/features/{id}/summaries, /admin/i18n pagination & usedBy.
        var groupsResp = HttpRequest.newBuilder(URI.create(BASE + "/admin/feature-groups")).timeout(requestTimeout())
                .header("Accept", "application/json")
                .header("Accept-Language", "pt-BR")
                .header("Authorization", "Bearer " + adminJwt)
                .GET().build();
        var groupsJson = json(http.send(groupsResp, HttpResponse.BodyHandlers.ofString()), 200);
        check(groupsJson.size() == 1
                && groupsJson.get(0).path("featureCount").longValue() == 2L
                && "Rotina diária".equals(groupsJson.get(0).path("title").asText()));
        var featuresJson = json(sendMethod("GET", "/admin/features", null, adminJwt), 200);
        check(featuresJson.size() == 2);
        for (var f : featuresJson) {
            if ("reports".equals(f.path("id").asText())) {
                check(f.path("restrictedUsersCount").longValue() == 1L && f.path("summariesCount").longValue() == 0L);
            } else if ("tasks".equals(f.path("id").asText())) {
                check(f.path("restrictedUsersCount").longValue() == 0L && f.path("summariesCount").longValue() == 1L);
            }
        }
        var userPerms = json(sendMethod("GET", "/admin/users/" + user.id() + "/features", null, adminJwt), 200);
        check(userPerms.path("featureIds").size() == 1
                && userPerms.path("permissions").size() == 1
                && admin.id().equals(userPerms.path("permissions").get(0).path("grantedBy").asText())
                && "ADMIN".equals(userPerms.path("permissions").get(0).path("grantedByName").asText()));
        var featureUsers = json(sendMethod("GET", "/admin/features/reports/users?page=0&size=20", null, adminJwt), 200);
        check(featureUsers.path("totalItems").longValue() == 1L
                && featureUsers.path("items").size() == 1
                && user.id().equals(featureUsers.path("items").get(0).path("userId").asText())
                && user.email().equals(featureUsers.path("items").get(0).path("userEmail").asText()));
        var featureSummaries = json(sendMethod("GET", "/admin/features/tasks/summaries?page=0&size=20", null, adminJwt), 200);
        check(featureSummaries.path("totalItems").longValue() == 1L
                && user.id().equals(featureSummaries.path("items").get(0).path("userId").asText())
                && "USER".equals(featureSummaries.path("items").get(0).path("userName").asText()));
        var singleSummaryAdmin = json(sendMethod("GET", "/admin/features/tasks/summaries/" + user.id(), null, adminJwt), 200);
        check(user.email().equals(singleSummaryAdmin.path("userEmail").asText()));
        var i18nPage = json(sendMethod("GET", "/admin/i18n?page=0&size=50&prefix=group.daily", null, adminJwt), 200);
        check(i18nPage.path("page").intValue() == 0
                && i18nPage.path("size").intValue() == 50
                && i18nPage.path("totalItems").longValue() == 2L
                && i18nPage.path("totalPages").intValue() == 1);
        var i18nDetail = json(sendMethod("GET", "/admin/i18n/group.daily.title", null, adminJwt), 200);
        check(i18nDetail.path("usageCount").intValue() == 1
                && "ADMIN".equals(i18nDetail.path("updatedByName").asText())
                && i18nDetail.path("usedBy").size() == 1
                && "FEATURE_GROUP".equals(i18nDetail.path("usedBy").get(0).path("type").asText()));

        check(sendMethod("DELETE", "/admin/i18n/group.daily.title", null, adminJwt).statusCode() == 409);
        check(sendMethod("DELETE", "/admin/users/" + user.id() + "/features/reports", null, adminJwt).statusCode() == 204);
        check(sendMethod("DELETE", "/admin/features/reports", null, adminJwt).statusCode() == 204);
        check(sendMethod("DELETE", "/admin/features/tasks", null, adminJwt).statusCode() == 204);
        check(sendMethod("DELETE", "/admin/feature-groups/daily", null, adminJwt).statusCode() == 204);
        for (String key : i18nKeys.keySet()) {
            check(sendMethod("DELETE", "/admin/i18n/" + key, null, adminJwt).statusCode() == 204);
        }
        check(sendMethod("DELETE", "/auth/sessions?includeCurrent=true", null, userJwt).statusCode() == 204);
        var revokedPtReq = HttpRequest.newBuilder(URI.create(BASE + "/app/menu")).timeout(requestTimeout())
                .header("Accept", "application/json")
                .header("Accept-Language", "pt-BR")
                .header("Authorization", "Bearer " + userJwt)
                .GET().build();
        var revokedMenu = http.send(revokedPtReq, HttpResponse.BodyHandlers.ofString());
        check("pt-BR".equals(revokedMenu.headers().firstValue("Content-Language").orElse("")));
        var revokedBody = json(revokedMenu, 401);
        check("SESSION_REVOKED".equals(revokedBody.path("code").asText())
                && "A sessão não está mais ativa".equals(revokedBody.path("detail").asText()));
        check(sendMethod("DELETE", "/auth/sessions?includeCurrent=true", null, adminJwt).statusCode() == 204);
        System.out.println(prefix + "_HTTP_APP_MODULES=PASS");
    }

    // AQK-32: Admin web API endpoints (users CRUD/pagination/safety guards, third-party sessions, system overview).
    void adminWebApiLifecycle(String prefix, KeyPair signer, MongoDatabase db) throws Exception {
        phase = "admin-web-api";
        resetDisposableLimiter(db, prefix);
        String adminJwt = authenticate(admin, signer);
        String userJwt = authenticate(user, signer);

        // RBAC and invalid pagination checks.
        check(sendMethod("GET", "/users", null, userJwt).statusCode() == 403);
        check(sendMethod("GET", "/admin/system/overview", null, userJwt).statusCode() == 403);
        check(sendMethod("GET", "/admin/users/" + user.id() + "/sessions", null, userJwt).statusCode() == 403);
        check(sendMethod("GET", "/users?page=0&size=101", null, adminJwt).statusCode() == 400);
        check(sendMethod("GET", "/users?page=-1&size=20", null, adminJwt).statusCode() == 400);

        // Paginated listing + safe literal regex search (no regex injection / ReDoS).
        var pageResp = sendMethod("GET", "/users?page=0&size=20", null, adminJwt);
        checkPrivateNoStore(pageResp);
        var usersPage = json(pageResp, 200);
        check(usersPage.path("totalItems").longValue() == 3L
                && usersPage.path("items").size() == 3
                && usersPage.path("totalPages").intValue() == 1);
        var literalSearch = json(sendMethod("GET", "/users?q=.*%2B%3F", null, adminJwt), 200);
        check(literalSearch.path("totalItems").longValue() == 0L);

        // 1-step POST /users: weak password rejects before persisting.
        String weakEmail = UUID.randomUUID() + "@example.invalid";
        temporaryEmails.add(weakEmail);
        var weakCreate = sendMethod("POST", "/users", JSON.writeValueAsString(Map.of(
                "name", "Weak User", "email", weakEmail, "roles", List.of("USER"), "initialPassword", "short")), adminJwt);
        check(weakCreate.statusCode() == 400);
        check(db.getCollection("users").countDocuments(new Document("email", weakEmail)) == 0L);

        // 1-step POST /users: valid roles + strong initialPassword.
        String managedEmail = UUID.randomUUID() + "@example.invalid";
        String initialPwd = "Managed-User-Init-" + UUID.randomUUID();
        String resetPwd = "Managed-User-Reset-" + UUID.randomUUID();
        temporaryEmails.add(managedEmail);
        temporaryPasswords.add(initialPwd);
        temporaryPasswords.add(resetPwd);
        var createdResp = sendMethod("POST", "/users", JSON.writeValueAsString(Map.of(
                "name", "Managed User", "email", managedEmail, "roles", List.of("USER"), "initialPassword", initialPwd)), adminJwt);
        var created = json(createdResp, 201);
        String managedId = created.required("id").textValue();
        check(created.path("hasCredentials").asBoolean()
                && created.path("enabled").asBoolean()
                && !created.path("createdAt").isNull()
                && created.path("lastLoginAt").isNull()
                && !createdResp.body().contains(initialPwd));

        // Update user profile & roles; self-demotion and self-disable rejected with 409.
        var updated = json(sendMethod("PUT", "/users/" + managedId, JSON.writeValueAsString(Map.of(
                "name", "Managed Updated", "email", managedEmail, "roles", List.of("USER"))), adminJwt), 200);
        check("Managed Updated".equals(updated.path("name").asText()));
        check(sendMethod("PUT", "/users/" + admin.id(), JSON.writeValueAsString(Map.of(
                "name", "ADMIN", "email", admin.email(), "roles", List.of("USER"))), adminJwt).statusCode() == 409);
        check(sendMethod("PUT", "/users/" + admin.id() + "/status",
                JSON.writeValueAsString(Map.of("enabled", false)), adminJwt).statusCode() == 409);

        // Log managed user in, then disable -> revokes session & blocks login.
        resetDisposableLimiter(db, prefix);
        Account managedAccount = new Account("USER", "Managed Updated", managedId, managedEmail, initialPwd);
        String managedJwt = authenticate(managedAccount, signer);
        var disabled = json(sendMethod("PUT", "/users/" + managedId + "/status",
                JSON.writeValueAsString(Map.of("enabled", false)), adminJwt), 200);
        check(!disabled.path("enabled").asBoolean());
        sessionRevoked(request("/auth/session", null, managedJwt));
        resetDisposableLimiter(db, prefix);
        login(managedEmail, initialPwd, 401);

        // Re-enable, promote to ADMIN, log in, then demote back to USER -> immediately revokes session (C1).
        check(json(sendMethod("PUT", "/users/" + managedId + "/status",
                JSON.writeValueAsString(Map.of("enabled", true)), adminJwt), 200).path("enabled").asBoolean());
        check(sendMethod("PUT", "/users/" + managedId, JSON.writeValueAsString(Map.of(
                "name", "Managed Updated", "email", managedEmail, "roles", List.of("ADMIN"))), adminJwt).statusCode() == 200);
        resetDisposableLimiter(db, prefix);
        String promotedJwt = authenticate(new Account("ADMIN", "Managed Updated", managedId, managedEmail, initialPwd), signer);
        check(sendMethod("PUT", "/users/" + managedId, JSON.writeValueAsString(Map.of(
                "name", "Managed Updated", "email", managedEmail, "roles", List.of("USER"))), adminJwt).statusCode() == 200);
        sessionRevoked(request("/auth/session", null, promotedJwt));

        // Log in, reset password -> revokes session & accepts only new password.
        resetDisposableLimiter(db, prefix);
        String managedJwt2 = authenticate(managedAccount, signer);
        check(sendMethod("PUT", "/users/" + managedId + "/password",
                JSON.writeValueAsString(Map.of("password", resetPwd)), adminJwt).statusCode() == 204);
        sessionRevoked(request("/auth/session", null, managedJwt2));
        resetDisposableLimiter(db, prefix);
        login(managedEmail, initialPwd, 401);
        String managedJwt3 = authenticate(new Account("USER", "Managed Updated", managedId, managedEmail, resetPwd), signer);
        String managedSid = json(request("/auth/session", null, managedJwt3), 200).required("sessionId").textValue();

        // Admin third-party sessions management.
        var sessionsResp = sendMethod("GET", "/admin/users/" + managedId + "/sessions", null, adminJwt);
        checkPrivateNoStore(sessionsResp);
        check(json(sessionsResp, 200).path("sessions").size() == 1);
        check(sendMethod("DELETE", "/admin/users/" + user.id() + "/sessions/" + managedSid, null, adminJwt).statusCode() == 404);
        check(sendMethod("DELETE", "/admin/users/" + managedId + "/sessions/" + managedSid, null, adminJwt).statusCode() == 204);
        check(sendMethod("DELETE", "/admin/users/" + managedId + "/sessions/" + managedSid, null, adminJwt).statusCode() == 204);
        sessionRevoked(request("/auth/session", null, managedJwt3));
        check(sendMethod("DELETE", "/admin/users/" + UUID.randomUUID() + "/sessions", null, adminJwt).statusCode() == 404);
        check(sendMethod("DELETE", "/admin/users/" + managedId + "/sessions", null, adminJwt).statusCode() == 204);

        // System overview: safe non-secret operational metrics only.
        var overviewResp = sendMethod("GET", "/admin/system/overview", null, adminJwt);
        checkPrivateNoStore(overviewResp);
        var overview = json(overviewResp, 200);
        var webPolicy = overview.path("webSessionPolicy");
        check("en".equals(overview.path("defaultLocale").asText())
                && overview.path("webAuthEnabled").asBoolean()
                && !overview.path("s3AvatarEnabled").asBoolean()
                && webPolicy.path("accessTokenTtlSeconds").longValue() == 300L
                && webPolicy.path("idleTimeoutSeconds").longValue() == 1800L
                && webPolicy.path("absoluteTimeoutSeconds").longValue() == 28800L
                && webPolicy.path("maxActiveSessions").intValue() == 3
                && overview.path("totalUsers").longValue() == 4L
                && overview.path("activeUsers").longValue() == 4L
                && overview.path("activeAdminCount").longValue() == 1L
                && overview.path("i18nKeys").longValue() > 0L
                && overview.path("activeSessions").path("total").longValue() >= 2L
                && !overview.has("supportedIcons")
                && !overviewResp.body().contains("mongodb")
                && !overviewResp.body().contains("hmac")
                && !overviewResp.body().contains("secret"));

        // Clean up temporary managed user and sessions before global rate-limit burst.
        db.getCollection("auth_sessions").deleteMany(new Document("userId", managedId));
        db.getCollection("user_credentials").deleteOne(new Document("_id", managedId));
        db.getCollection("users").deleteOne(new Document("_id", managedId));
        check(sendMethod("DELETE", "/auth/sessions?includeCurrent=true", null, userJwt).statusCode() == 204);
        check(sendMethod("DELETE", "/auth/sessions?includeCurrent=true", null, adminJwt).statusCode() == 204);
        System.out.println(prefix + "_HTTP_ADMIN_WEB_API=PASS");
    }

    HttpResponse<String> webRequest(String path, String body, String cookieValue, String bearer, String origin, String channel, String secFetchSite, String acceptLanguage) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(BASE + path)).timeout(requestTimeout())
                .header("Accept", "application/json");
        if (origin != null) builder.header("Origin", origin);
        if (channel != null) builder.header("X-Client-Channel", channel);
        if (secFetchSite != null) builder.header("Sec-Fetch-Site", secFetchSite);
        if (acceptLanguage != null) builder.header("Accept-Language", acceptLanguage);
        if (cookieValue != null) builder.header("Cookie", "__Secure-aqk_refresh=" + cookieValue);
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.POST(HttpRequest.BodyPublishers.noBody());
        }
        var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        var allowCredentials = response.headers().allValues("Access-Control-Allow-Credentials");
        // Quarkus CORSFilter emits "false" explicitly when Origin matches quarkus.http.cors.origins.
        check(allowCredentials.isEmpty() || allowCredentials.equals(List.of("false")));
        return response;
    }

    void verifyWebJwt(Account account, KeyPair signer, String jwt) throws Exception {
        String[] parts = jwt.split("\\.", -1);
        check(parts.length == 3);
        var decoder = Base64.getUrlDecoder();
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(signer.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(US_ASCII));
        check(verifier.verify(decoder.decode(parts[2])));
        var header = JSON.readTree(decoder.decode(parts[0]));
        String kid = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(signer.getPublic().getEncoded()));
        check("RS256".equals(header.path("alg").textValue()) && kid.equals(header.path("kid").textValue()));
        var claims = JSON.readTree(decoder.decode(parts[1]));
        long issued = claims.path("iat").longValue();
        long now = Instant.now().getEpochSecond();
        check(ISSUER.equals(claims.path("iss").textValue()) && single(claims.path("aud"), AUDIENCE)
                && account.id().equals(claims.path("sub").textValue()) && account.email().equals(claims.path("upn").textValue())
                && claims.path("groups").isArray() && single(claims.path("groups"), account.role())
                && claims.path("sid").textValue().matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                && issued <= now && now - issued <= 30 && claims.path("exp").longValue() == issued + 300);
        issuedTokens.add(jwt);
    }

    String extractWebCookie(HttpResponse<String> response) {
        var cookies = response.headers().allValues("Set-Cookie");
        check(cookies.size() == 1);
        String header = cookies.getFirst();
        check(header.startsWith("__Secure-aqk_refresh=")
                && header.contains("Path=/api/auth/web")
                && header.contains("HttpOnly")
                && header.contains("SameSite=Strict")
                && header.contains("Secure")
                && !header.toLowerCase(java.util.Locale.ROOT).contains("domain="));
        String value = header.substring("__Secure-aqk_refresh=".length(), header.indexOf(';'));
        if (!value.isEmpty()) issuedRefreshTokens.add(value);
        return value;
    }

    // AQK-31: Same-Origin Web SPA channel with HttpOnly refresh cookie, CSRF guard, isolation and eviction.
    void webAuthLifecycle(String prefix, KeyPair signer, MongoDatabase db) throws Exception {
        phase = "web-auth-csrf";
        resetDisposableLimiter(db, prefix);
        String origin = "https://web.example.invalid";
        String loginBody = JSON.writeValueAsString(Map.of("email", sessionAccount.email(), "password", sessionAccount.password()));

        // Missing anti-CSRF header and cross-site Sec-Fetch-Site must fail 403 localized before payload validation.
        var csrfBlocked = webRequest("/auth/web/login", "{}", null, null, origin, null, "same-origin", "pt-BR");
        checkNoStore(csrfBlocked);
        check(csrfBlocked.headers().allValues("Set-Cookie").isEmpty());
        check(json(csrfBlocked, 403).path("detail").asText().equals("Origem da requisição web não permitida"));

        var crossSiteBlocked = webRequest("/auth/web/login", loginBody, null, null, origin, "web", "cross-site", "pt-BR");
        checkNoStore(crossSiteBlocked);
        check(crossSiteBlocked.headers().allValues("Set-Cookie").isEmpty());
        check(json(crossSiteBlocked, 403).path("detail").asText().equals("Origem da requisição web não permitida"));

        // ADMIN account can also authenticate on WEB channel (RBAC stays on /users* and /admin/*).
        phase = "web-auth-admin";
        String adminLoginBody = JSON.writeValueAsString(Map.of("email", admin.email(), "password", admin.password()));
        var adminWebResp = webRequest("/auth/web/login", adminLoginBody, null, null, origin, "web", "same-origin", "en");
        checkNoStore(adminWebResp);
        String adminWebCookie = extractWebCookie(adminWebResp);
        var adminWebBody = json(adminWebResp, 200);
        check(!adminWebBody.has("refreshToken") && "WEB".equals(adminWebBody.path("channel").asText()));
        verifyWebJwt(admin, signer, adminWebBody.required("accessToken").textValue());
        var adminWebLogout = webRequest("/auth/web/logout", null, adminWebCookie, null, origin, "web", "same-origin", "en");
        checkNoStore(adminWebLogout);
        check(adminWebLogout.statusCode() == 204 && extractWebCookie(adminWebLogout).isEmpty());

        // Keep mobile session active to verify web eviction never touches MOBILE.
        phase = "web-auth-eviction";
        resetDisposableLimiter(db, prefix);
        String mobileJwt = authenticate(sessionAccount, signer);
        String mobileRefresh = issuedRefreshTokens.getLast();

        // Open 4 WEB sessions (with identity quota temporarily cleared in disposable E2E DB).
        String webJwt1 = null;
        String webRefresh1 = null;
        String webJwt4 = null;
        String webRefresh4 = null;
        for (int i = 1; i <= 4; i++) {
            resetDisposableLimiter(db, prefix);
            var resp = webRequest("/auth/web/login", loginBody, null, null, origin, "web", "same-origin", "en");
            checkNoStore(resp);
            String cookie = extractWebCookie(resp);
            check(cookie.matches("[A-Za-z0-9_-]{43}"));
            var body = json(resp, 200);
            check(!body.has("refreshToken")
                    && "WEB".equals(body.path("channel").asText())
                    && body.path("expiresIn").longValue() == 300L
                    && body.path("idleTimeoutSeconds").longValue() == 1800L
                    && body.has("idleExpiresAt")
                    && body.has("sessionExpiresAt"));
            String jwt = body.required("accessToken").textValue();
            verifyWebJwt(sessionAccount, signer, jwt);
            if (i == 1) { webJwt1 = jwt; webRefresh1 = cookie; }
            if (i == 4) { webJwt4 = jwt; webRefresh4 = cookie; }
        }
        // Oldest WEB session (1) evicted; MOBILE session remains active.
        sessionRevoked(request("/auth/session", null, webJwt1));
        check(request("/auth/session", null, mobileJwt).statusCode() == 200);
        var activeSessions = json(sendMethod("GET", "/auth/sessions", null, webJwt4), 200).required("sessions");
        int webCount = 0;
        int mobileCount = 0;
        for (var s : activeSessions) {
            if ("WEB".equals(s.path("channel").asText())) webCount++;
            if ("MOBILE".equals(s.path("channel").asText())) mobileCount++;
        }
        check(webCount == 3 && mobileCount == 1);

        // Channel isolation: MOBILE refresh cookie rejected on /auth/web/refresh; WEB rejected on /auth/refresh.
        phase = "web-auth-isolation";
        var mobileOnWeb = webRequest("/auth/web/refresh", null, mobileRefresh, null, origin, "web", "same-origin", "en");
        check(mobileOnWeb.statusCode() == 401 && extractWebCookie(mobileOnWeb).isEmpty());
        errorBody(request("/auth/refresh", JSON.writeValueAsString(Map.of("refreshToken", webRefresh4)), null),
                401, "Unauthorized", "Invalid refresh token");
        check(request("/auth/session", null, mobileJwt).statusCode() == 200);

        // Evicted WEB refresh cookie rejected with cleared cookie.
        var evictedRefresh = webRequest("/auth/web/refresh", null, webRefresh1, null, origin, "web", "same-origin", "en");
        check(evictedRefresh.statusCode() == 401 && extractWebCookie(evictedRefresh).isEmpty());

        // Valid WEB refresh rotates cookie and issues new short-lived JWT.
        phase = "web-auth-refresh";
        var rotatedResp = webRequest("/auth/web/refresh", null, webRefresh4, null, origin, "web", "same-origin", "en");
        checkNoStore(rotatedResp);
        String rotatedCookie = extractWebCookie(rotatedResp);
        check(!rotatedCookie.equals(webRefresh4) && rotatedCookie.matches("[A-Za-z0-9_-]{43}"));
        var rotatedBody = json(rotatedResp, 200);
        check(!rotatedBody.has("refreshToken") && "WEB".equals(rotatedBody.path("channel").asText()));
        String rotatedJwt = rotatedBody.required("accessToken").textValue();
        verifyWebJwt(sessionAccount, signer, rotatedJwt);

        // Cookie-only logout revokes WEB session and clears cookie.
        phase = "web-auth-logout";
        var logoutResp = webRequest("/auth/web/logout", null, rotatedCookie, null, origin, "web", "same-origin", "en");
        checkNoStore(logoutResp);
        check(logoutResp.statusCode() == 204 && extractWebCookie(logoutResp).isEmpty());
        sessionRevoked(request("/auth/session", null, rotatedJwt));
        sessionRevoked(request("/auth/session", null, webJwt4));

        // Clean up remaining mobile and evicted/active web sessions for this account.
        phase = "web-auth-cleanup";
        check(sendMethod("DELETE", "/auth/sessions?includeCurrent=true", null, mobileJwt).statusCode() == 204);
        sessionRevoked(request("/auth/session", null, mobileJwt));
        System.out.println(prefix + "_HTTP_WEB_AUTH=PASS");
    }

    // AQK-29: global default HTTP rate limit active automatically in prod profile.
    void globalHttpRateLimit(String prefix) throws Exception {
        phase = "global-rate-limit";
        // Wait if close to the end of the 60s fixed window so the burst stays in one window.
        long remaining = 60 - Instant.now().getEpochSecond() % 60;
        if (remaining <= 10) Thread.sleep((remaining + 1) * 1000);
        for (int i = 0; i < 10; i++) {
            check(sendMethod("GET", "/status", null, null).statusCode() == 200);
        }
        boolean limited = false;
        for (int i = 0; i < 310; i++) {
            var resp = sendMethod("GET", "/profile/me", null, null);
            if (resp.statusCode() == 429) {
                var body = json(resp, 429);
                long retryAfter = Long.parseLong(resp.headers().firstValue("Retry-After").orElse("0"));
                check("RATE_LIMIT_EXCEEDED".equals(body.path("code").asText())
                        && retryAfter >= 1
                        && "private, no-store".equals(resp.headers().firstValue("Cache-Control").orElse(""))
                        && "no-cache".equals(resp.headers().firstValue("Pragma").orElse("")));
                limited = true;
                break;
            }
            check(resp.statusCode() == 401);
        }
        check(limited);
        check(sendMethod("GET", "/status", null, null).statusCode() == 200);
        System.out.println(prefix + "_HTTP_GLOBAL_RATE_LIMIT=PASS");
    }

    String authenticate(Account account) throws Exception {
        return authenticate(account, keys);
    }

    String authenticate(Account account, KeyPair signer) throws Exception {
        return verifyLogin(account, signer, login(account.email(), account.password(), 200));
    }

    String verifyLogin(Account account, KeyPair signer, JsonNode body) throws Exception {
        check(body.size() == 7 && "Bearer".equals(body.path("tokenType").textValue())
                && body.path("expiresIn").intValue() == 900);
        check(body.path("user").equals(JSON.valueToTree(Map.of("id", account.id(), "name", account.name(),
                "email", account.email(), "roles", List.of(account.role())))));
        checkRefreshMaterial(body);
        String jwt = body.required("accessToken").textValue();
        String[] parts = jwt.split("\\.", -1);
        check(parts.length == 3);
        var decoder = Base64.getUrlDecoder();
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(signer.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(US_ASCII));
        check(verifier.verify(decoder.decode(parts[2])));
        var header = JSON.readTree(decoder.decode(parts[0]));
        String kid = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(signer.getPublic().getEncoded()));
        check("RS256".equals(header.path("alg").textValue()) && kid.equals(header.path("kid").textValue()));
        var claims = JSON.readTree(decoder.decode(parts[1]));
        long issued = claims.path("iat").longValue();
        long now = Instant.now().getEpochSecond();
        check(ISSUER.equals(claims.path("iss").textValue()) && single(claims.path("aud"), AUDIENCE)
                && account.id().equals(claims.path("sub").textValue()) && account.email().equals(claims.path("upn").textValue())
                && claims.path("groups").isArray() && single(claims.path("groups"), account.role())
                && issued <= now && now - issued <= 30 && claims.path("exp").longValue() == issued + 900);
        issuedTokens.add(jwt);
        return jwt;
    }

    static void verifySeededUserResponse(JsonNode found, Account target) {
        check(found.size() == 8
                && target.id().equals(found.path("id").asText())
                && target.name().equals(found.path("name").asText())
                && target.email().equals(found.path("email").asText())
                && found.path("roles").equals(JSON.valueToTree(List.of(target.role())))
                && found.path("enabled").asBoolean()
                && found.path("hasCredentials").asBoolean()
                && found.path("createdAt").isNull()
                && !found.path("lastLoginAt").isNull());
        Instant.parse(found.path("lastLoginAt").textValue());
    }

    String exercise(String prefix, int marginSeconds) throws Exception {
        phase = "login-400";
        login("", wrong, 400);
        // Keep the two admissions and the blocked request in one fixed window.
        long remaining = 300 - Instant.now().getEpochSecond() % 300;
        if (remaining <= marginSeconds) Thread.sleep((remaining + 1) * 1000);
        phase = "login-401";
        login(admin.email(), wrong, 401);
        phase = "admin-jwt";
        String adminToken = authenticate(admin);
        phase = "login-429";
        login(admin.email(), admin.password(), 429);
        phase = "user-jwt";
        String userToken = authenticate(user);
        System.out.println(prefix + "_HTTP_LOGIN_JWT_RATE_LIMIT=PASS");
        String path = "/users/" + user.id();
        phase = "anonymous-401";
        var anonymous = request(path, null, null);
        check(anonymous.statusCode() == 401 && anonymous.body().isBlank()
                && anonymous.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Bearer"));
        phase = "user-403";
        var forbidden = request(path, null, userToken);
        check(forbidden.statusCode() == 403 && forbidden.body().isBlank());
        phase = "admin-200";
        var found = json(request(path, null, adminToken), 200);
        verifySeededUserResponse(found, user);
        return adminToken;
    }

    void checkLog(String log) {
        check(!log.isBlank());
        for (String jwt : issuedTokens) check(!log.contains(jwt));
        for (String refresh : issuedRefreshTokens) check(!log.contains(refresh));
        for (String password : temporaryPasswords) check(!log.contains(password));
        for (String email : temporaryEmails) check(!log.contains(email));
        for (String forbidden : List.of(admin.password(), user.password(), sessionAccount.password(), wrong,
                admin.email(), user.email(), sessionAccount.email(),
                hmac, "PRIVATE KEY", "Bearer ", "accessToken", "refreshToken", "passwordHash", "mongodb://",
                "__Secure-aqk_refresh=",
                "Login processing failed", "Web login processing failed",
                "Session processing failed", "Web session processing failed",
                "Password change failed",
                "Active session check failed", "Avatar rate-limit check failed",
                "User operation failed", "Admin session operation failed", "System overview collection failed",
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()).substring(40, 84))) {
            check(!log.contains(forbidden));
        }
    }

    void run(Path tmp) throws Exception {
        String run = System.getenv("CI_PIPELINE_NUMBER");
        String database = System.getenv("MONGODB_DATABASE");
        check(run.matches("[1-9][0-9]{0,17}") && MONGO.equals(System.getenv("MONGODB_URI"))
                && ("api_quarkus_it_e2e_" + run).equals(database) && !Files.exists(RESULT)
                && tmp.toString().matches("/tmp/aqk-http\\.[a-zA-Z0-9]{8}") && !Files.isSymbolicLink(tmp));
        var manifest = candidate(run);
        phase = "disposable-server";
        try (var client = MongoClients.create(MONGO)) {
            var options = client.getDatabase("admin").runCommand(new Document("getCmdLineOpts", 1));
            check(("/tmp/aqk-e2e-" + run).equals(options.getEmbedded(List.of("parsed", "storage", "dbPath"), String.class)));
            var db = client.getDatabase(database);
            phase = "seed";
            seed(db, run);
            phase = "launch";
            Path log = tmp.resolve("api.log");
            checkExtraction(manifest);
            Process api = start(tmp, log, database);
            try {
                phase = "readiness";
                ready(api::isAlive, manifest.path("serviceName").asText(), Duration.ofSeconds(60));
                System.out.println("AQK8_HTTP_HEALTH_IDENTITY=PASS");
                exercise("AQK8", 15);
                check(api.isAlive());
                System.out.println("AQK8_HTTP_RBAC=PASS");
                phase = "persisted-limiter";
                check(db.getCollection("login_rate_limit_windows").countDocuments() >= 3);
                phase = "sessions";
                sessionLifecycle("AQK8", keys, db);
                webAuthLifecycle("AQK8", keys, db);
                appModulesLifecycle("AQK8", keys, db);
                adminWebApiLifecycle("AQK8", keys, db);
                globalHttpRateLimit("AQK8");
                check(api.isAlive());
            } finally {
                api.destroy();
                if (!api.waitFor(5, TimeUnit.SECONDS)) {
                    api.destroyForcibly();
                    check(api.waitFor(3, TimeUnit.SECONDS));
                }
            }
            phase = "log-redaction";
            checkLog(Files.readString(log));
        }
        phase = "evidence";
        check(manifest.equals(candidate(run)));
        Files.writeString(RESULT, manifest.put("httpE2e", "passed").toString() + "\n", StandardOpenOption.CREATE_NEW);
        System.out.println("AQK8_HTTP_E2E=PASS SHA256=" + manifest.path("sha256").asText()
                + " INVENTORY_SHA256=" + manifest.path("inventorySha256").asText()
                + " EVIDENCE_SHA256=" + digest(RESULT));
    }

    void selfTest() throws Exception {
        check(single(JSON.valueToTree(List.of(AUDIENCE)), AUDIENCE));
        check(!single(JSON.valueToTree(List.of(AUDIENCE, "extra")), AUDIENCE));
        String synthetic = randomValue() + "." + randomValue() + "." + randomValue();
        String syntheticRefresh = randomValue();
        issuedTokens.add(synthetic);
        issuedRefreshTokens.add(syntheticRefresh);
        checkLog("clean");
        for (String sensitive : List.of(hmac, admin.password(), user.email(), "Bearer ", "PRIVATE KEY", synthetic,
                syntheticRefresh)) {
            try {
                checkLog("prefix " + sensitive);
            } catch (IllegalStateException expected) {
                continue;
            }
            throw new IllegalStateException();
        }
        Path tmp = Files.createTempDirectory("aqk-inventory-");
        Path original = tmp.resolve("original");
        Path extraction = tmp.resolve("extraction");
        Path source = original.resolve("quarkus-run.jar");
        Path file = extraction.resolve("quarkus-run.jar");
        try {
            Files.createDirectory(original);
            Files.createDirectory(extraction);
            Files.writeString(source, "original");
            Files.writeString(file, "original");
            String expected = inventoryDigest(original);
            checkInventory(original, extraction, expected);
            Files.writeString(file, "altered");
            // Reject both simple extraction drift and coordinated manifest drift.
            for (String claimed : List.of(expected, inventoryDigest(extraction))) {
                boolean rejected = false;
                try {
                    checkInventory(original, extraction, claimed);
                } catch (IllegalStateException failure) {
                    rejected = true;
                }
                check(rejected);
            }
            Files.writeString(file, "original");
            checkInventory(original, extraction, expected);
            System.out.println("AQK8_HTTP_INVENTORY_SELFTEST=PASS");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(source);
            Files.deleteIfExists(extraction);
            Files.deleteIfExists(original);
            Files.delete(tmp);
        }
        System.out.println("AQK8_HTTP_SELFTEST=PASS");
    }

    public static void main(String[] args) {
        try {
            check(args.length == 1);
            var test = new AqkHttpE2e();
            if (args[0].equals("--self-test")) test.selfTest();
            else test.run(Path.of(args[0]));
        } catch (Exception | LinkageError failure) {
            System.err.println("AQK8_HTTP_E2E=FAIL phase=" + phase + " type=" + failure.getClass().getSimpleName());
            System.exit(1);
        }
    }
}

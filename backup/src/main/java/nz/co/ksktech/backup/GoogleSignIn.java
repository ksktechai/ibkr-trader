package nz.co.ksktech.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import jakarta.enterprise.context.ApplicationScoped;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * The owner's permission to use Google Drive, given once in the browser ({@link #connect}) and kept in this app's own
 * volume. The permission is {@code drive.file}: Google lets this app see and change only files it made itself.
 */
@ApplicationScoped
public class GoogleSignIn {

    static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    private final Settings cfg;

    public GoogleSignIn(Settings cfg) {
        this.cfg = cfg;
    }

    /** The app's identity, from the file downloaded in the Google console. */
    private record Client(String id, String secret) {
    }

    private Client client() throws IOException {
        if (!Files.isRegularFile(cfg.clientFile())) {
            throw new IOException("the Google key file is missing: secrets/google_oauth_client.json");
        }
        JsonNode n = Http.JSON.readTree(Files.readAllBytes(cfg.clientFile())).path("installed");
        if (n.path("client_id").asText().isBlank()) {
            throw new IOException("the Google key file isn't a \"Desktop app\" client");
        }
        return new Client(n.path("client_id").asText(), n.path("client_secret").asText());
    }

    private Path tokenFile() {
        return cfg.dataDir().resolve("google-token");
    }

    boolean connected() {
        return Files.isRegularFile(tokenFile());
    }

    /** A short-lived access key for one backup run. */
    String accessToken() throws IOException {
        if (!connected()) throw new IOException("not connected to Google yet: run the connect step (docs/BACKUP.md)");
        Client c = client();
        try {
            return token(Map.of("client_id", c.id(), "client_secret", c.secret(), "grant_type", "refresh_token",
                    "refresh_token", Files.readString(tokenFile()).trim())).path("access_token").asText();
        } catch (Http.Refused e) {
            if ("invalid_grant".equals(e.reason)) {
                throw new IOException("Google has ended the sign-in: run the connect step again (docs/BACKUP.md)");
            }
            throw e;
        }
    }

    private JsonNode token(Map<String, String> form) throws IOException {
        JsonNode n = Http.json(Http.send("Google sign-in", HttpRequest.newBuilder(URI.create(cfg.google().tokenUrl()))
                .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(Http.form(form)))));
        if (n.path("access_token").asText().isBlank()) throw new IOException("Google sign-in: no access key in the answer");
        return n;
    }

    /**
     * Shows a Google link, waits for the browser to come back to this computer with the answer, and stores the
     * permission. The random state and code challenge make sure the answer belongs to this very request.
     */
    void connect(Consumer<String> show) throws IOException {
        Client c = client();
        String state = random();
        String verifier = random();
        CompletableFuture<String> code = new CompletableFuture<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(cfg.connect().bind(), cfg.connect().port()), 0);
        String redirect = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", x -> {
            Map<String, String> q = query(x.getRequestURI().getRawQuery());
            boolean ours = state.equals(q.get("state"));
            boolean ok = ours && q.get("code") != null;
            byte[] page = (ok ? "Done. You can close this page and go back to the terminal."
                    : ours ? "Google was not given permission. Nothing was changed." : "Nothing to do here.")
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            x.sendResponseHeaders(ours ? 200 : 404, page.length);
            try (var body = x.getResponseBody()) {
                body.write(page);
            }
            if (ok) code.complete(q.get("code"));
            else if (ours) code.completeExceptionally(new IOException("permission was not given"));
        });
        server.start();
        try {
            Map<String, String> p = new LinkedHashMap<>();
            p.put("client_id", c.id());
            p.put("redirect_uri", redirect);
            p.put("response_type", "code");
            p.put("scope", SCOPE);
            p.put("access_type", "offline");
            p.put("prompt", "consent");
            p.put("state", state);
            p.put("code_challenge", challenge(verifier));
            p.put("code_challenge_method", "S256");
            show.accept(cfg.google().authUrl() + "?" + Http.form(p));
            JsonNode n = token(Map.of("client_id", c.id(), "client_secret", c.secret(), "code",
                    code.get(cfg.connect().timeout().toMillis(), TimeUnit.MILLISECONDS), "code_verifier", verifier,
                    "grant_type", "authorization_code", "redirect_uri", redirect));
            if (n.path("refresh_token").asText().isBlank()) throw new IOException("Google gave no lasting permission");
            if (!java.util.List.of(n.path("scope").asText().split(" ")).contains(SCOPE)) {
                throw new IOException("the Drive box wasn't ticked on Google's page: connect again and tick it");
            }
            store(n.path("refresh_token").asText());
        } catch (TimeoutException e) {
            throw new IOException("no answer from the browser in " + cfg.connect().timeout().toMinutes() + " minutes");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IOException(e.getCause().getMessage());
        } finally {
            server.stop(1);
        }
    }

    private void store(String refreshToken) throws IOException {
        Files.createDirectories(cfg.dataDir());
        Path tmp = Files.createTempFile(cfg.dataDir(), "token", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(tmp, refreshToken);
        Files.move(tmp, tokenFile(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String part : raw == null ? new String[0] : raw.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0) m.put(part.substring(0, eq), URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    private static String random() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

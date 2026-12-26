package nz.co.ksktech.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/** One folder per trading day, against a small Google Drive that remembers what is where. */
class DayFolderTest {

    @TempDir
    Path dir;
    private HttpServer google;
    private int keep = 14;

    private static final class Thing {
        String name;
        String parent;
        boolean folder;
        boolean binned;
    }

    private final Map<String, Thing> drive = new TreeMap<>();
    private int nextId;
    private boolean movesFail;
    private boolean uploadsFail;
    private Thing uploading;

    @BeforeEach
    void setUp() throws IOException {
        google = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        google.createContext("/", this::answer);
        google.start();
        Files.writeString(dir.resolve("client.json"), "{\"installed\":{\"client_id\":\"id\",\"client_secret\":\"s\"}}");
        for (String s : List.of("trader", "tiger-trader")) {
            Files.createDirectories(dir.resolve("source").resolve(s));
            Files.writeString(dir.resolve("source").resolve(s).resolve("journal.jsonl"), "{}\n");
        }
        Files.createDirectories(dir.resolve("data"));
        Files.writeString(dir.resolve("data/google-token"), "R");
        add("taihoro-backup-app", null, true);
    }

    @AfterEach
    void stop() {
        google.stop(0);
    }

    private String add(String name, String parent, boolean folder) {
        Thing t = new Thing();
        t.name = name;
        t.parent = parent;
        t.folder = folder;
        String id = "id" + nextId++;
        drive.put(id, t);
        return id;
    }

    private static String param(String query, String name) {
        for (String p : (query == null ? "" : query).split("&")) {
            if (p.startsWith(name + "=")) return URLDecoder.decode(p.substring(name.length() + 1), StandardCharsets.UTF_8);
        }
        return null;
    }

    private static String quoted(String q, String regex) {
        var m = java.util.regex.Pattern.compile(regex).matcher(q);
        return m.find() ? m.group(1) : null;
    }

    private synchronized void answer(HttpExchange x) throws IOException {
        byte[] body = x.getRequestBody().readAllBytes();
        String path = x.getRequestURI().getPath();
        String query = x.getRequestURI().getRawQuery();
        String out = "{}";
        int status = 200;
        if (path.equals("/token")) {
            out = "{\"access_token\":\"A\"}";
        } else if (path.equals("/drive/v3/files") && x.getRequestMethod().equals("GET")) {
            String q = param(query, "q");
            String parent = quoted(q, "'([^']+)' in parents");
            String name = quoted(q, "name = '([^']+)'");
            List<Map<String, String>> found = drive.entrySet().stream().filter(e -> !e.getValue().binned)
                    .filter(e -> parent == null || parent.equals(e.getValue().parent))
                    .filter(e -> name == null || name.equals(e.getValue().name))
                    .filter(e -> !q.contains("mimeType = ") || e.getValue().folder)
                    .map(e -> Map.of("id", e.getKey(), "name", e.getValue().name, "mimeType",
                            e.getValue().folder ? "application/vnd.google-apps.folder" : "application/gzip")).toList();
            out = Http.JSON.writeValueAsString(Map.of("files", found));
        } else if (path.equals("/drive/v3/files")) {
            JsonNode n = Http.JSON.readTree(body);
            out = "{\"id\":\"" + add(n.path("name").asText(), n.path("parents").path(0).asText(null), true) + "\"}";
        } else if (path.equals("/upload/drive/v3/files")) {
            JsonNode n = Http.JSON.readTree(body);
            uploading = new Thing();
            uploading.name = n.path("name").asText();
            uploading.parent = n.path("parents").path(0).asText();
            if (uploadsFail) status = 500;
            x.getResponseHeaders().set("Location", url() + "/session");
        } else if (path.equals("/session")) {
            String id = add(uploading.name, uploading.parent, false);
            Path got = Files.write(dir.resolve("got"), body);
            out = "{\"id\":\"" + id + "\",\"md5Checksum\":\"" + BackupJob.md5(got) + "\"}";
        } else if (x.getRequestMethod().equals("PATCH")) {
            Thing t = drive.get(path.substring(path.lastIndexOf('/') + 1));
            if (param(query, "addParents") != null) {
                if (movesFail) status = 500;
                else if (t.parent.equals(param(query, "removeParents"))) t.parent = param(query, "addParents");
            }
            if (Http.JSON.readTree(body).path("trashed").asBoolean()) t.binned = true;
        } else {
            status = 405;                                  // anything else, above all a permanent delete
        }
        byte[] b = out.getBytes(StandardCharsets.UTF_8);
        x.sendResponseHeaders(status, b.length);
        x.getResponseBody().write(b);
        x.close();
    }

    private String url() {
        return "http://127.0.0.1:" + google.getAddress().getPort();
    }

    private record Cfg(Path sourceDir, Path dataDir, List<String> sources, List<String> required, int keep, Map<String, String> only,
                       String folder, Path clientFile, Google google, Connect connect, Telegram telegram) implements Settings {
    }

    private record G(String authUrl, String tokenUrl, String apiUrl, String uploadUrl) implements Settings.Google {
    }

    private record C(String bind, int port, Duration timeout) implements Settings.Connect {
    }

    private record T(String url, Optional<String> tokenFile, Optional<String> chatId) implements Settings.Telegram {
    }

    private BackupJob job() {
        Cfg cfg = new Cfg(dir.resolve("source"), dir.resolve("data"), List.of("trader", "tiger-trader"), List.of("trader"), keep,
                Map.of(), "taihoro-backup-app", dir.resolve("client.json"), new G("x", url() + "/token", url(), url()),
                new C("127.0.0.1", 0, Duration.ofSeconds(1)), new T(url(), Optional.empty(), Optional.empty()));
        return new BackupJob(cfg, new GoogleSignIn(cfg), new Drive(cfg), new Telegram(cfg));
    }

    private static Instant ny(String t) {
        return LocalDateTime.parse(t).atZone(Days.NEW_YORK).toInstant();
    }

    /** Everything not in the bin, as folder/name, without the main folder. */
    private TreeSet<String> tree() {
        TreeSet<String> out = new TreeSet<>();
        drive.forEach((id, t) -> {
            if (t.binned || t.parent == null || drive.get(t.parent).binned) return;
            Thing p = drive.get(t.parent);
            out.add((p.parent == null ? "" : p.name + "/") + t.name + (t.folder ? "/" : ""));
        });
        return out;
    }

    @Test
    void eachTradingDayGetsOneFolderWithEveryBotInIt() {
        job().ifDue(ny("2026-12-24T18:01"));
        job().ifDue(ny("2026-12-29T03:00"));                 // caught up in the night: it is the 28th's
        job().now(ny("2026-12-29T03:10"));                   // by hand: the calendar day
        assertThat(tree()).containsExactly("2026-12-24/", "2026-12-24/tiger-trader-2026-12-24-1801.tar.gz",
                "2026-12-24/trader-2026-12-24-1801.tar.gz",
                "2026-12-28/", "2026-12-28/tiger-trader-2026-12-29-0300.tar.gz", "2026-12-28/trader-2026-12-29-0300.tar.gz",
                "2026-12-29/", "2026-12-29/tiger-trader-2026-12-29-0310.tar.gz", "2026-12-29/trader-2026-12-29-0310.tar.gz");
    }

    @Test
    void twoBackupsOfOneDayShareTheFolder() {
        job().now(ny("2026-12-24T18:01"));
        job().now(ny("2026-12-24T19:01"));
        assertThat(drive.values().stream().filter(t -> t.folder)).hasSize(2);     // the main one and the day's
    }

    @Test
    void looseCopiesFromBeforeMoveIntoTheirDayAndOtherFilesStay() {
        add("trader-2026-12-23-1801.tar.gz", "id0", false);
        add("trader-2026-12-24-0912.tar.gz", "id0", false);
        add("tiger-trader-2026-12-24-1801.tar.gz", "id0", false);
        add("my notes about trader.txt", "id0", false);
        job().now(ny("2026-12-28T18:01"));
        assertThat(tree()).containsExactly("2026-12-23/", "2026-12-23/trader-2026-12-23-1801.tar.gz",
                "2026-12-24/", "2026-12-24/tiger-trader-2026-12-24-1801.tar.gz", "2026-12-24/trader-2026-12-24-0912.tar.gz",
                "2026-12-28/", "2026-12-28/tiger-trader-2026-12-28-1801.tar.gz", "2026-12-28/trader-2026-12-28-1801.tar.gz",
                "my notes about trader.txt");
    }

    @Test
    void theNewestFewPerBotStayAndEmptyFoldersGo() {
        keep = 2;
        String day = add("2026-12-22", "id0", true);
        add("trader-2026-12-22-1801.tar.gz", day, false);
        String kept = add("2026-12-21", "id0", true);
        add("trader-2026-12-21-1801.tar.gz", kept, false);
        add("something else.txt", kept, false);              // not a copy: it and its folder stay
        add("tiger-trader-2026-01-05-1801.tar.gz", "id0", false);   // old, but only this bot's second newest
        add("trader-2026-12-23-1801.tar.gz", "id0", false);
        job().now(ny("2026-12-24T18:01"));
        assertThat(tree()).containsExactly("2026-01-05/", "2026-01-05/tiger-trader-2026-01-05-1801.tar.gz",
                "2026-12-21/", "2026-12-21/something else.txt",
                "2026-12-23/", "2026-12-23/trader-2026-12-23-1801.tar.gz",
                "2026-12-24/", "2026-12-24/tiger-trader-2026-12-24-1801.tar.gz", "2026-12-24/trader-2026-12-24-1801.tar.gz");
    }

    @Test
    void nothingIsMovedOrBinnedWhenNoNewCopyWasSaved() {
        keep = 1;
        uploadsFail = true;
        add("trader-2026-12-22-1801.tar.gz", "id0", false);
        add("trader-2026-12-23-1801.tar.gz", "id0", false);
        assertThat(job().now(ny("2026-12-24T18:01"))).isFalse();
        assertThat(tree()).contains("trader-2026-12-22-1801.tar.gz", "trader-2026-12-23-1801.tar.gz");
    }

    @Test
    void aProblemWithSortingIsNoFailedBackupAndLosesNothing() {
        keep = 1;
        movesFail = true;
        add("trader-2026-12-23-1801.tar.gz", "id0", false);
        assertThat(job().now(ny("2026-12-24T18:01"))).isTrue();
        assertThat(tree()).contains("trader-2026-12-23-1801.tar.gz", "2026-12-24/trader-2026-12-24-1801.tar.gz");
        assertThat(drive.values()).noneMatch(t -> t.binned);
        movesFail = false;
        keep = 14;
        job().now(ny("2026-12-28T18:01"));                   // next time it works
        assertThat(tree()).contains("2026-12-23/trader-2026-12-23-1801.tar.gz");
    }
}

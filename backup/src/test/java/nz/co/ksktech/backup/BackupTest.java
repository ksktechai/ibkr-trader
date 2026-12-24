package nz.co.ksktech.backup;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The whole backup against a fake Google and a fake Telegram, offline. */
class BackupTest {

    @TempDir
    Path dir;
    private final WireMockServer web = new WireMockServer(options().dynamicPort());
    /** Google's upload address. Not WireMock: that unpacks a gzip body before anyone can look at it. */
    private com.sun.net.httpserver.HttpServer uploadServer;
    private final List<byte[]> received = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile boolean damage;
    private Settings cfg;
    private List<String> sources = List.of("trader", "tiger-collector", "tiger-trader");
    private GoogleSignIn google;
    private BackupJob job;

    private record Cfg(Path sourceDir, Path dataDir, List<String> sources, List<String> required, int keep, java.util.Map<String, String> only, String folder,
                       Path clientFile, Google google, Connect connect, Telegram telegram) implements Settings {
    }

    private record G(String authUrl, String tokenUrl, String apiUrl, String uploadUrl) implements Settings.Google {
    }

    private record C(String bind, int port, Duration timeout) implements Settings.Connect {
    }

    private record T(String url, Optional<String> tokenFile, Optional<String> chatId) implements Settings.Telegram {
    }

    @BeforeEach
    void setUp() throws IOException {
        web.start();
        uploadServer = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        uploadServer.createContext("/", x -> {
            byte[] body = x.getRequestBody().readAllBytes();
            received.add(body);
            byte[] answer = ("{\"id\":\"BAD\",\"md5Checksum\":\"" + (damage ? "00" : md5(body)) + "\"}").getBytes();
            x.sendResponseHeaders(200, answer.length);
            x.getResponseBody().write(answer);
            x.close();
        });
        uploadServer.start();
        Files.writeString(dir.resolve("client.json"), "{\"installed\":{\"client_id\":\"id-1\",\"client_secret\":\"SECRET-1\"}}");
        Files.writeString(dir.resolve("tg"), "TOKEN-TG\n");
        for (String s : List.of("trader", "tiger-collector")) {
            Files.createDirectories(dir.resolve("source").resolve(s).resolve("history/2026-12-24"));
            Files.writeString(dir.resolve("source").resolve(s).resolve("journal.jsonl"), "{}\n");
            Files.writeString(dir.resolve("source").resolve(s).resolve("history/2026-12-24/RETO.csv"), "a,b\n");
        }
        Files.createDirectories(dir.resolve("source/tiger-trader"));
        Files.createDirectories(dir.resolve("data"));
        Files.writeString(dir.resolve("data/google-token"), "REFRESH-1");
        build(14);
        web.stubFor(post("/token").willReturn(okJson("{\"access_token\":\"ACCESS-1\"}")));
        web.stubFor(get(urlPathEqualTo("/drive/v3/files")).withQueryParam("q", containing("mimeType"))
                .willReturn(okJson("{\"files\":[{\"id\":\"F1\",\"name\":\"taihoro-backup-app\"}]}")));
        web.stubFor(get(urlPathEqualTo("/drive/v3/files")).withQueryParam("q", containing("in parents"))
                .willReturn(okJson("{\"files\":[]}")));
        web.stubFor(post(urlPathEqualTo("/upload/drive/v3/files"))
                .willReturn(ok().withHeader("Location", uploadUrl() + "/upload/session")));
        web.stubFor(patch(urlPathMatching("/drive/v3/files/.*")).willReturn(okJson("{\"id\":\"x\"}")));
        web.stubFor(post("/botTOKEN-TG/sendMessage").willReturn(okJson("{\"ok\":true}")));
    }

    @AfterEach
    void stop() {
        uploadServer.stop(0);
        web.stop();
    }

    private void build(int keep) {
        cfg = new Cfg(dir.resolve("source"), dir.resolve("data"), sources,
                List.of("trader"), keep, java.util.Map.of("reports", "\\d{4}-\\d\\d-\\d\\d\\.txt"), "taihoro-backup-app", dir.resolve("client.json"),
                new G("https://accounts.example/auth", web.baseUrl() + "/token", web.baseUrl(), uploadUrl()),
                new C("127.0.0.1", 0, Duration.ofSeconds(5)),
                new T(web.baseUrl(), Optional.of(dir.resolve("tg").toString()), Optional.of("42")));
        google = new GoogleSignIn(cfg);
        job = new BackupJob(cfg, google, new Drive(cfg), new Telegram(cfg));
    }

    private String uploadUrl() {
        return "http://127.0.0.1:" + uploadServer.getAddress().getPort();
    }

    private static String md5(byte[] b) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("MD5").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Instant ny(String t) {
        return LocalDateTime.parse(t).atZone(Days.NEW_YORK).toInstant();
    }

    private List<String> telegrams() {
        return web.findAll(postRequestedFor(urlEqualTo("/botTOKEN-TG/sendMessage"))).stream()
                .map(r -> java.net.URLDecoder.decode(r.getBodyAsString(), java.nio.charset.StandardCharsets.UTF_8)).toList();
    }

    private int uploads() {
        return received.size();
    }

    @Test
    void aFinishedTradingDayIsBackedUpOnceAndSaidOnce() {
        job.ifDue(ny("2026-12-24T17:59"));                 // the 23rd is due
        job.ifDue(ny("2026-12-24T17:59"));
        assertThat(uploads()).isEqualTo(2);                // the unused third bot is empty
        job.ifDue(ny("2026-12-24T18:01"));
        assertThat(uploads()).isEqualTo(4);
        assertThat(telegrams()).hasSize(2);
        assertThat(telegrams().get(0)).contains("(2026-12-23) saved").contains("trader: 2 files").contains("tiger-trader: empty, skipped");
        web.verify(postRequestedFor(urlPathEqualTo("/upload/drive/v3/files"))
                .withRequestBody(containing("trader-2026-12-24-1801.tar.gz")).withRequestBody(containing("F1")));
        job.ifDue(ny("2026-12-26T18:30"));                 // Saturday
        assertThat(uploads()).isEqualTo(4);
    }

    @Test
    void whatIsUploadedOpensAndHoldsEverything() throws IOException {
        job.now(ny("2026-12-24T18:01"));
        Path got = dir.resolve("got.tar.gz");
        Files.write(got, received.getFirst());
        assertThat(Archive.check(got)).isEqualTo(2);
        try (var in = new org.apache.commons.compress.archivers.tar.TarArchiveInputStream(
                new java.util.zip.GZIPInputStream(Files.newInputStream(got)))) {
            assertThat(in.getNextEntry().getName()).isEqualTo("data/history/2026-12-24/RETO.csv");
        }
        assertThat(dir.resolve("data").toFile().list()).containsExactly("google-token");   // no leftovers
    }

    @Test
    void aDamagedUploadIsBinnedReportedAndTriedAgain() {
        damage = true;
        job.ifDue(ny("2026-12-24T18:01"));
        job.ifDue(ny("2026-12-24T19:01"));
        web.verify(patchRequestedFor(urlPathEqualTo("/drive/v3/files/BAD")));
        assertThat(telegrams()).hasSize(1).first().asString().contains("BACKUP FAILED (2026-12-24)").contains("differs");
        damage = false;
        job.ifDue(ny("2026-12-24T20:01"));
        assertThat(telegrams()).hasSize(2).last().asString().contains("saved");
    }

    /** One bot failing all night must not upload the others again every hour and push good copies out. */
    @Test
    void onlyWhatFailedIsRepeated() throws IOException {
        Files.delete(dir.resolve("source/tiger-trader"));
        job.ifDue(ny("2026-12-24T18:01"));
        job.ifDue(ny("2026-12-24T19:01"));
        assertThat(uploads()).isEqualTo(2);
        assertThat(telegrams()).hasSize(1);
    }

    @Test
    void anEmptyTradingRecordIsAFailure() throws IOException {
        try (var all = Files.walk(dir.resolve("source/trader"))) {
            for (Path p : all.filter(Files::isRegularFile).toList()) Files.delete(p);
        }
        assertThat(job.now(ny("2026-12-24T18:01"))).isFalse();
        assertThat(telegrams().getFirst()).contains("trader: its data folder is empty");
    }

    @Test
    void onlyOwnCopiesBeyondTheNewestFewGoToTheBin() {
        build(2);
        web.stubFor(get(urlPathEqualTo("/drive/v3/files")).withQueryParam("q", containing("in parents")).willReturn(okJson(
                """
                {"files":[{"id":"A","name":"trader-2026-12-21-1800.tar.gz"},{"id":"B","name":"trader-2026-12-22-1800.tar.gz"},
                {"id":"C","name":"trader-2026-12-24-1801.tar.gz"},{"id":"D","name":"tiger-trader-2026-01-01-1800.tar.gz"},
                {"id":"E","name":"my notes about trader.txt"}]}""")));
        job.now(ny("2026-12-24T18:01"));
        assertThat(web.findAll(patchRequestedFor(anyUrl()))).extracting(r -> r.getUrl().replaceAll(".*/([A-Z])\\?.*", "$1"))
                .containsExactly("A");
        web.verify(0, deleteRequestedFor(anyUrl()));       // never a permanent delete
    }

    @Test
    void nothingIsBinnedWhenTheNewCopyFailed() {
        build(1);
        web.stubFor(post(urlPathEqualTo("/upload/drive/v3/files")).willReturn(aResponse().withStatus(403)
                .withBody("{\"error\":{\"errors\":[{\"reason\":\"storageQuotaExceeded\"}]}}")));
        assertThat(job.now(ny("2026-12-24T18:01"))).isFalse();
        web.verify(0, patchRequestedFor(anyUrl()));
        assertThat(telegrams().getFirst()).contains("HTTP 403 storageQuotaExceeded");
    }

    @Test
    void anEndedSignInSaysWhatToDoAndNothingLeaks() {
        web.stubFor(post("/token").willReturn(aResponse().withStatus(400).withBody("{\"error\":\"invalid_grant\"}")));
        job.now(ny("2026-12-24T18:01"));
        assertThat(telegrams().getFirst()).contains("run the connect step again").doesNotContain("SECRET-1")
                .doesNotContain("REFRESH-1").doesNotContain("TOKEN-TG");
    }

    @Test
    void connectAsksOnlyForItsOwnFilesAndStoresTheTokenPrivately() throws Exception {
        Files.delete(dir.resolve("data/google-token"));
        web.stubFor(post("/token").willReturn(okJson("{\"access_token\":\"A\",\"refresh_token\":\"NEW\",\"scope\":\""
                + GoogleSignIn.SCOPE + "\"}")));
        google.connect(url -> browser(url, "code=CODE-1", true));
        assertThat(dir.resolve("data/google-token")).hasContent("NEW");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("data/google-token"))))
                .isEqualTo("rw-------");
        web.verify(postRequestedFor(urlEqualTo("/token")).withRequestBody(containing("code=CODE-1"))
                .withRequestBody(containing("code_verifier=")));
    }

    @Test
    void anAnswerFromSomeoneElseIsIgnored() {
        assertThatThrownBy(() -> google.connect(url -> browser(url, "code=EVIL", false))).hasMessageContaining("no answer");
        web.verify(0, postRequestedFor(urlEqualTo("/token")));
        assertThat(dir.resolve("data/google-token")).hasContent("REFRESH-1");
    }

    @Test
    void refusingOnGooglesPageChangesNothing() {
        assertThatThrownBy(() -> google.connect(url -> browser(url, "error=access_denied", true)))
                .hasMessageContaining("permission was not given");
        assertThat(dir.resolve("data/google-token")).hasContent("REFRESH-1");
    }

    /** The owner's browser: comes back to the local address Google was told, with or without the right state. */
    private static void browser(String url, String answer, boolean rightState) {
        assertThat(url).contains("drive.file").contains("code_challenge_method=S256").doesNotContain("SECRET-1");
        String u = java.net.URLDecoder.decode(url, java.nio.charset.StandardCharsets.UTF_8);
        String back = find(u, "redirect_uri=([^&]+)");
        String state = rightState ? find(u, "&state=([^&]+)") : "guess";
        try {
            HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(back + "/?state=" + state + "&" + answer))
                    .build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String find(String s, String regex) {
        var m = Pattern.compile(regex).matcher(s);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    @Test
    void aCutOffArchiveIsNoticed() throws IOException {
        Path a = dir.resolve("a.tar.gz");
        Archive.pack(dir.resolve("source/trader"), a, f -> true);
        byte[] b = Files.readAllBytes(a);
        Files.write(a, java.util.Arrays.copyOf(b, b.length / 2));
        assertThatThrownBy(() -> Archive.check(a)).isInstanceOf(IOException.class);
    }

    @Test
    void daysAreNewYorkDays() {
        assertThat(Days.finished(Instant.parse("2026-12-24T22:59:00Z"))).contains(LocalDate.of(2026, 12, 23));
        assertThat(Days.finished(Instant.parse("2026-12-24T23:00:00Z"))).contains(LocalDate.of(2026, 12, 24));
        assertThat(Days.finished(Instant.parse("2026-12-27T12:00:00Z"))).isEmpty();
        assertThat(Days.finished(Instant.parse("2026-12-28T12:00:00Z"))).isEmpty();   // Monday morning: still Sunday's
    }

    @Test
    void dataOnlyEverGoesToGooglesAddress() {
        web.stubFor(post(urlPathEqualTo("/upload/drive/v3/files"))
                .willReturn(ok().withHeader("Location", "https://somewhere.example/upload")));
        assertThat(job.now(ny("2026-12-24T18:01"))).isFalse();
        assertThat(telegrams().getFirst()).contains("unexpected address");
    }

    /** The reports folder also holds large exports and scripts: only the daily reports are copied. */
    @Test
    void fromTheReportsFolderOnlyTheDailyReportsAreCopied() throws IOException {
        Path r = Files.createDirectories(dir.resolve("source/reports/quant-review"));
        Files.writeString(r.resolveSibling("2026-12-23.txt"), "log");
        Files.writeString(r.resolveSibling("export.zip"), "big");
        Files.writeString(r.resolveSibling("2026-12-23.txt.bak"), "x");
        Files.writeString(r.resolve("2026-12-22.txt"), "copy in a subfolder");
        sources = List.of("reports");
        build(14);
        assertThat(job.now(ny("2026-12-24T18:01"))).isTrue();
        assertThat(telegrams().getFirst()).contains("reports: 1 files");
        Path got = dir.resolve("got.tar.gz");
        Files.write(got, received.getFirst());
        try (var in = new org.apache.commons.compress.archivers.tar.TarArchiveInputStream(
                new java.util.zip.GZIPInputStream(Files.newInputStream(got)))) {
            assertThat(in.getNextEntry().getName()).isEqualTo("data/2026-12-23.txt");
            assertThat(in.getNextEntry()).isNull();
        }
    }
}

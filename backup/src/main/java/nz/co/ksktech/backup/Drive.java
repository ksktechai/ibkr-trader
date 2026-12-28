package nz.co.ksktech.backup;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.enterprise.context.ApplicationScoped;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The few Google Drive calls the backup needs. There is no permanent delete: old copies go to the Drive bin. */
@ApplicationScoped
public class Drive {

    record Item(String id, String name, boolean isFolder) {
    }

    private static final String FOLDER = "application/vnd.google-apps.folder";
    private final Settings cfg;

    public Drive(Settings cfg) {
        this.cfg = cfg;
    }

    /** This app's own folder in My Drive; made the first time. */
    String folder(String token) throws IOException {
        List<Item> found = find(token, "name = '" + cfg.folder() + "' and mimeType = '" + FOLDER + "' and trashed = false");
        return found.isEmpty() ? newFolder(token, Map.of("name", cfg.folder(), "mimeType", FOLDER)) : found.getFirst().id();
    }

    /** The folder of one day inside this app's folder; made when it isn't there. */
    String dayFolder(String token, String parent, String day) throws IOException {
        List<Item> found = find(token, "'" + parent + "' in parents and name = '" + day + "' and mimeType = '" + FOLDER
                + "' and trashed = false");
        return found.isEmpty() ? newFolder(token, Map.of("name", day, "mimeType", FOLDER, "parents", List.of(parent)))
                : found.getFirst().id();
    }

    private String newFolder(String token, Map<String, Object> what) throws IOException {
        String id = Http.json(Http.send("creating the Drive folder", request(token, "/drive/v3/files?fields=id")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Http.JSON.writeValueAsString(what))))).path("id").asText();
        if (id.isBlank()) throw new IOException("creating the Drive folder: no answer about it");
        return id;
    }

    /** What this app made in there: files and folders. */
    List<Item> inside(String token, String folder) throws IOException {
        return find(token, "'" + folder + "' in parents and trashed = false");
    }

    private List<Item> find(String token, String query) throws IOException {
        List<Item> out = new ArrayList<>();
        String page = "";
        do {
            JsonNode n = Http.json(Http.send("looking in Drive", request(token, "/drive/v3/files?pageSize=1000"
                    + "&fields=" + Http.enc("nextPageToken,files(id,name,mimeType)") + "&q=" + Http.enc(query)
                    + (page.isEmpty() ? "" : "&pageToken=" + Http.enc(page))).GET()));
            n.path("files").forEach(f -> out.add(new Item(f.path("id").asText(), f.path("name").asText(),
                    FOLDER.equals(f.path("mimeType").asText()))));
            page = n.path("nextPageToken").asText("");
        } while (!page.isEmpty());
        return out;
    }

    /** Uploads and compares Google's checksum with ours. A copy that differs goes to the bin and is an error. */
    void upload(String token, String folder, String name, Path file, String md5) throws IOException {
        var start = Http.send("starting the upload", request(token,
                "/upload/drive/v3/files?uploadType=resumable&fields=id,md5Checksum")
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("X-Upload-Content-Type", "application/gzip")
                .header("X-Upload-Content-Length", Long.toString(Files.size(file)))
                .POST(HttpRequest.BodyPublishers.ofString(Http.JSON.writeValueAsString(
                        Map.of("name", name, "parents", List.of(folder))))));
        String to = start.headers().firstValue("Location").orElse("");
        if (!to.startsWith(cfg.google().uploadUrl() + "/")) throw new IOException("upload: unexpected address from Google");
        JsonNode n = Http.json(Http.send("uploading " + name, HttpRequest.newBuilder(URI.create(to))
                .timeout(Duration.ofMinutes(30)).header("Content-Type", "application/gzip")
                .PUT(HttpRequest.BodyPublishers.ofFile(file))));
        if (!md5.equalsIgnoreCase(n.path("md5Checksum").asText())) {
            if (!n.path("id").asText().isBlank()) bin(token, n.path("id").asText());
            throw new IOException("Google's copy of " + name + " differs from ours");
        }
    }

    /** Into another folder; the file itself stays as it is. */
    void move(String token, String id, String from, String to) throws IOException {
        Http.send("moving a copy into its day's folder", request(token, "/drive/v3/files/" + Http.enc(id)
                + "?fields=id&addParents=" + Http.enc(to) + "&removeParents=" + Http.enc(from))
                .header("Content-Type", "application/json").method("PATCH", HttpRequest.BodyPublishers.ofString("{}")));
    }

    /** Google empties the bin after 30 days; until then a copy can be put back. */
    void bin(String token, String id) throws IOException {
        Http.send("moving an old copy to the bin", request(token, "/drive/v3/files/" + Http.enc(id) + "?fields=id")
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"trashed\":true}")));
    }

    private HttpRequest.Builder request(String token, String path) {
        return HttpRequest.newBuilder(URI.create(cfg.google().apiUrl() + path)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + token);
    }
}

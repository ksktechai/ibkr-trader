package nz.co.ksktech.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;

/** Small helpers around the JDK's HTTP client. Error texts never contain the request, so no key can end up in a log. */
final class Http {

    static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    /** An answer other than 2xx: the status and the service's short reason. */
    static final class Refused extends IOException {
        final int status;
        final String reason;

        Refused(String what, int status, String reason) {
            super(what + ": HTTP " + status + (reason.isEmpty() ? "" : " " + reason));
            this.status = status;
            this.reason = reason;
        }
    }

    private Http() {
    }

    static HttpResponse<String> send(String what, HttpRequest.Builder request) throws IOException {
        HttpResponse<String> r;
        try {
            r = CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(what + ": interrupted");
        } catch (IOException e) {
            throw new IOException(what + ": no connection (" + e.getClass().getSimpleName() + ")");
        }
        if (r.statusCode() / 100 != 2) throw new Refused(what, r.statusCode(), reason(r.body()));
        return r;
    }

    static JsonNode json(HttpResponse<String> r) throws IOException {
        JsonNode n = r.body() == null || r.body().isBlank() ? null : JSON.readTree(r.body());
        if (n == null || !n.isObject()) throw new IOException("unexpected answer: not a JSON object");
        return n;
    }

    static String form(Map<String, String> fields) {
        return fields.entrySet().stream().map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Google sends {"error":"invalid_grant"} or {"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}. */
    private static String reason(String body) {
        try {
            JsonNode e = JSON.readTree(body).path("error");
            String r = e.isTextual() ? e.asText() : e.path("errors").path(0).path("reason").asText(e.path("status").asText(""));
            return r.matches("[A-Za-z_]{1,60}") ? r : "";
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }
}

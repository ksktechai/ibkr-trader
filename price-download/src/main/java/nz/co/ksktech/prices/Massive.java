package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * One GET at a time to Massive (or, with a contact address instead of a key, to the SEC). The key goes in the header, never in an address, and only to Massive's own address. Nothing is repeated
 * here: every request, repeats and next pages included, passes the {@link Gate} first.
 */
final class Massive {

    static {
        // Java quietly sends a GET again when the connection drops before an answer. That would get past our limit, so: one attempt, always.
        // Read once by Java when its HTTP client is first used, so it is set before that.
        System.setProperty("jdk.httpclient.redirects.retrylimit", "1");
        System.setProperty("jdk.httpclient.disableRetryConnect", "true");
    }

    static final ObjectMapper JSON = new ObjectMapper();

    /** This request failed; asking again may help. */
    static class Failed extends Exception {
        /** The trouble is at Massive or on the way there: give it some minutes before the next try. */
        final boolean trouble;

        Failed(String message) {
            this(message, false);
        }

        Failed(String message, boolean trouble) {
            super(message);
            this.trouble = trouble;
        }
    }

    /** They answered that there is no such thing. */
    static final class NotThere extends Failed {
        NotThere(String message) {
            super(message);
        }
    }

    /** We never reached Massive (no network, computer just woke up). */
    static final class Offline extends Failed {
        Offline(String message) {
            super(message);
        }
    }

    /** Too many requests: wait as long as told. */
    static final class TooMany extends Failed {
        final Duration wait;

        TooMany(Duration wait) {
            super("429 too many requests, waiting " + wait.toSeconds() + " s");
            this.wait = wait;
        }
    }

    /** No point in going on: wrong key, or not in the plan. */
    static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    private final URI base;
    private final String key;
    private final String header, value;
    private final Gate gate;
    private final Duration timeout;
    private long sent;

    Massive(URI base, String key, Gate gate, Duration timeout) {
        this(base, key, "Authorization", "Bearer " + key, gate, timeout);
    }

    /** The SEC's free files want no key, but the name and e-mail address of whoever asks. */
    static Massive sec(URI base, String contact, Gate gate, Duration timeout) {
        return new Massive(base, contact, "User-Agent", contact, gate, timeout);
    }

    private Massive(URI base, String key, String header, String value, Gate gate, Duration timeout) {
        this.header = header;
        this.value = value;
        this.base = base;
        this.key = key;
        this.gate = gate;
        this.timeout = timeout;
    }

    long sent() {
        return sent;
    }

    /** {@code address}: a path with its question, or a full {@code next_url}. */
    JsonNode get(String address) throws Failed, IOException, InterruptedException {
        URI uri = base.resolve(address);
        if (!base.getScheme().equals(uri.getScheme()) || !base.getAuthority().equals(uri.getAuthority())) {
            throw new Failed("the next page points to another site: " + uri.getHost());
        }
        if (uri.getRawQuery() != null && uri.getRawQuery().toLowerCase().contains("apikey")) throw new Failed("the address holds a key");
        gate.pass();
        long id = ++sent;
        String shown = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery().replaceAll("cursor=[^&]*", "cursor=..."));
        Log.say(">>> [" + id + "] GET " + shown);
        HttpResponse<String> r;
        // A new client each time, so no connection is kept open for 13 seconds and found closed.
        try (HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(20)).build()) {
            r = http.send(HttpRequest.newBuilder(uri).timeout(timeout).header(header, value)
                    .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
        } catch (ConnectException | HttpConnectTimeoutException e) {
            Log.say("<<< [" + id + "] no connection");
            throw new Offline("no connection to " + base.getHost());
        } catch (IOException e) {
            Log.say("<<< [" + id + "] " + e.getClass().getSimpleName());
            throw new Failed("no complete answer (" + e.getClass().getSimpleName() + ")", true);
        }
        Log.say("<<< [" + id + "] " + r.statusCode() + ", " + r.body().length() + " characters");
        int s = r.statusCode();
        if (s == 429) throw new TooMany(retryAfter(r.headers().firstValue("Retry-After").orElse("")));
        if (s == 401 || s == 403) throw new Refused(base.getHost() + " refused (" + s + "): " + reason(r.body()));
        if (s == 404) throw new NotThere("answer 404: " + reason(r.body()));
        if (s != 200) throw new Failed("answer " + s + ": " + reason(r.body()), s >= 500);
        try {
            JsonNode n = JSON.readTree(r.body());
            if (n == null || !n.isObject()) throw new Failed("the answer isn't what was expected");
            return n;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new Failed("the answer is incomplete or not JSON", true);
        }
    }

    static Duration retryAfter(String header) {
        return header.matches("[0-9]{1,4}") ? Duration.ofSeconds(Math.max(Gate.GAP.toSeconds(), Long.parseLong(header))) : Duration.ofSeconds(60);
    }

    /** Massive's own words, short and never with our key in them. */
    private String reason(String body) {
        String text = body;
        try {
            JsonNode n = JSON.readTree(body);
            text = n.path("message").asText(n.path("error").asText("no reason given"));
        } catch (IOException e) {
            // not JSON: show the start of it
        }
        text = text.replace(key, "(key)").replaceAll("\\s+", " ");
        return text.length() > 200 ? text.substring(0, 200) : text;
    }
}

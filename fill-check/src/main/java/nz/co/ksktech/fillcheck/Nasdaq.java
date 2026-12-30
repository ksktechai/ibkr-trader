package nz.co.ksktech.fillcheck;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/** The only web address this program knows: Nasdaq's free list of trading halts for one day. */
final class Nasdaq {

    static URI address(LocalDate day) {
        return URI.create("https://www.nasdaqtrader.com/rss.aspx?feed=tradehalts&haltdate=" + DateTimeFormatter.ofPattern("MMddyyyy").format(day));
    }

    String halts(LocalDate day) throws IOException, InterruptedException {
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build()) {
            var r = http.send(HttpRequest.newBuilder(address(day)).timeout(Duration.ofSeconds(30)).header("Accept", "application/rss+xml, application/xml, text/xml").GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) throw new IOException("Nasdaq answers " + r.statusCode());
            return r.body();
        }
    }
}

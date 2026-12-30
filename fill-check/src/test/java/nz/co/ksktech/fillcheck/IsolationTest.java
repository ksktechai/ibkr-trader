package nz.co.ksktech.fillcheck;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** It can ask IBKR for past executions and past prices, and Nasdaq for its halt list. No order, no account figure, no other address, no key. */
class IsolationTest {
    @Test void onlyTheseQuestions() throws Exception {
        TreeSet<String> calls = new TreeSet<>(), web = new TreeSet<>();
        try (var s = Files.walk(Path.of("src"))) {
            for (Path p : s.filter(x -> x.toString().contains("/main/") || x.toString().contains("/ibkr/")).filter(Files::isRegularFile).toList()) {
                String code = Files.readString(p);
                var m = Pattern.compile("client\\.(\\w+)\\(").matcher(code);
                while (m.find()) calls.add(m.group(1));
                assertThat(code).as(p.toString()).doesNotContain("placeOrder", "cancelOrder", "reqGlobalCancel", "reqAccount", "reqPositions", "reqPnL", "com.ib.client.Order", "getenv", "getMethod(", "ProcessBuilder", "Runtime.");
                if (!p.endsWith("Gateway.java")) assertThat(code).as(p.toString()).doesNotContain("EClient");
                if (!p.endsWith("Nasdaq.java")) assertThat(code).as(p.toString()).doesNotContain("java.net");
                var u = Pattern.compile("https?://[^\"&]+").matcher(code);
                while (u.find()) web.add(u.group());
            }
        }
        assertThat(calls).containsExactly("eConnect", "eDisconnect", "isConnected", "reqExecutions", "reqHistoricalTicks");
        assertThat(web).containsExactly("http://apache.org/xml/features/disallow-doctype-decl", "https://www.nasdaqtrader.com/rss.aspx?feed=tradehalts");
        assertThat(Files.readString(Path.of("src/ibkr/java/nz/co/ksktech/fillcheck/Main.java"))).contains("new Gateway(\"ib-gateway\", 4004,").doesNotContain("4003", "4001");
    }

    @Test void theContainerCanOnlyWriteToItsOwnFolder() throws Exception {
        String s = Files.readString(Path.of("docker-compose.yml"));
        assertThat(s).contains("trader:/source/trader:ro", "fill-check-data:/own", "read_only: true", "cap_drop: [\"ALL\"]", "no-new-privileges:true", "external: true").doesNotContain("secrets", "docker.sock", "env_file", "ports:");
        assertThat(Pattern.compile("^\\s+- \\S+:/", Pattern.MULTILINE).matcher(s).results().count()).isEqualTo(2);
        String once = Files.readString(Path.of("once.sh"));
        assertThat(once).contains("--read-only", "--cap-drop ALL", "no-new-privileges", "--rm", "trader-data:/source/trader:ro").doesNotContain("secrets", "docker.sock", "docker compose", "restart", "docker stop", "docker rm");
        assertThat(Files.readString(Path.of("now.sh"))).doesNotContain("secrets", " rm ", " down", "restart", " stop");
    }
}

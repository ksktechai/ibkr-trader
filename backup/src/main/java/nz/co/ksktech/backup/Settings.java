package nz.co.ksktech.backup;

import io.smallrye.config.ConfigMapping;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

@ConfigMapping(prefix = "backup")
public interface Settings {
    Path sourceDir();

    Path dataDir();

    List<String> sources();

    List<String> required();

    int keep();

    String folder();

    Path clientFile();

    Google google();

    Connect connect();

    Telegram telegram();

    interface Google {
        String authUrl();

        String tokenUrl();

        String apiUrl();

        /** The only address files are sent to. */
        String uploadUrl();
    }

    interface Connect {
        String bind();

        int port();

        Duration timeout();
    }

    interface Telegram {
        String url();

        Optional<String> tokenFile();

        Optional<String> chatId();
    }
}

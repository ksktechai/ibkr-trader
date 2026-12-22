package nz.co.ksktech.trader.notify;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import nz.co.ksktech.trader.config.TraderConfig;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

@ApplicationScoped
public class NotifierProducer {

    @Produces
    @Singleton
    Optional<TelegramClient> telegramClient(TraderConfig cfg) {
        return cfg.telegram().tokenFile()
                .filter(f -> !f.isBlank())
                .map(f -> new TelegramClient(cfg.telegram().apiBaseUrl(), readToken(Path.of(f))));
    }

    @Produces
    @ApplicationScoped
    Notifier notifier(TraderConfig cfg, Optional<TelegramClient> client) {
        if (client.isPresent() && cfg.telegram().chatId().isPresent()) {
            return new TelegramNotifier(client.get(), cfg.telegram().chatId().get());
        }
        return new LogNotifier();
    }

    private static String readToken(Path file) {
        try {
            String token = Files.readString(file).trim();
            if (token.isEmpty()) throw new IllegalStateException("telegram token file is empty: " + file);
            return token;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read telegram token file " + file, e);
        }
    }
}

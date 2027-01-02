package nz.co.ksktech.trader.past;

import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.source.yaml.YamlConfigSource;
import nz.co.ksktech.trader.config.TraderConfig;

import java.io.IOException;
import java.util.Map;

/** The bot's own settings from application.yaml, as registered for the history test. Never from the environment: nothing can be tried out by accident. */
public final class RegisteredRules {

    private RegisteredRules() {
    }

    public static TraderConfig load() throws IOException { return with(Map.of()); }

    /** The same with some settings changed, for a study that names them (docs/SIGNAL-COUNT.md). The registered tests only use {@link #load()}. */
    static TraderConfig with(Map<String, String> changed) throws IOException {
        Map<String, String> all = new java.util.HashMap<>(changed);
        all.put("trader.strategy.kind", "smallcap");
        return new SmallRyeConfigBuilder().withMapping(TraderConfig.class).addDefaultInterceptors()
                .withSources(new YamlConfigSource(RegisteredRules.class.getResource("/application.yaml")),
                        new PropertiesConfigSource(all, "history test", 900))
                .build().getConfigMapping(TraderConfig.class);
    }
}

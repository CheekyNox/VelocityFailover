package pl.blixy.velocityFailover.config;

import net.kyori.adventure.key.InvalidKeyException;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Copies the bundled config.yml on first start and reads it into a {@link FailoverConfig}; a missing key keeps its default. */
public final class ConfigLoader {

    private static final Logger LOGGER = LoggerFactory.getLogger(ConfigLoader.class);
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final List<TitleFrame> DEFAULT_WAITING_TITLES = List.of(
            new TitleFrame("<red><bold>Server unavailable.</bold>", "<gray>Please wait..."),
            new TitleFrame("<red><bold>Server unavailable..</bold>", "<gray>Please wait..."),
            new TitleFrame("<red><bold>Server unavailable...</bold>", "<gray>Please wait..."));
    private static final List<TitleFrame> DEFAULT_CONNECTING_TITLES = List.of(
            new TitleFrame("<green><bold>Reconnecting.</bold>", "<gray>Please wait..."),
            new TitleFrame("<green><bold>Reconnecting..</bold>", "<gray>Please wait..."),
            new TitleFrame("<green><bold>Reconnecting...</bold>", "<gray>Please wait..."));
    private static final List<String> DEFAULT_SHUTDOWN_KEYWORDS = List.of(
            "Server closed", "Server shutting down", "Connection reset", "Read timed out");

    private ConfigLoader() {}

    public static FailoverConfig load(Path dataDirectory) throws IOException {
        Path file = dataDirectory.resolve("config.yml");
        if (!Files.exists(file)) {
            Files.createDirectories(dataDirectory);
            try (InputStream bundled = ConfigLoader.class.getClassLoader().getResourceAsStream("config.yml")) {
                if (bundled != null) {
                    Files.copy(bundled, file);
                }
            }
        }

        try (InputStream in = Files.newInputStream(file)) {
            return read(new Section(new Yaml().load(in)));
        }
    }

    private static FailoverConfig read(Section root) {
        Set<String> servers = new HashSet<>();
        for (Object group : root.section("groups").values().values()) {
            servers.addAll(new Section(group).strings("servers", List.of()));
        }

        Map<String, String> serverNames = new HashMap<>();
        for (Map.Entry<String, Object> entry : root.section("server-names").values().entrySet()) {
            if (entry.getValue() instanceof String label && !label.isBlank()) {
                serverNames.put(entry.getKey(), label);
            }
        }

        Section recovery = root.section("recovery");
        Section messages = root.section("messages");
        Section titles = root.section("titles");
        Section sounds = root.section("sounds");
        Section actionBar = root.section("action-bar");
        String waiting = messages.string("waiting-action-bar", "<yellow>Connecting to the server <gray>{spinner}");
        List<Component> frames = waiting.isBlank()
                ? List.of()
                : actionBar.strings("spinner-frames", List.of("[|]", "[/]", "[-]", "[\\]")).stream()
                        .map(frame -> MINI_MESSAGE.deserialize(waiting.replace("{spinner}", frame)))
                        .toList();
        Title.Times notificationTitleTimes = Title.Times.times(
                clampedMillis(titles, "fade-in-ms", 300, 0),
                clampedMillis(titles, "stay-ms", 2500, 0),
                clampedMillis(titles, "fade-out-ms", 500, 0));
        Title.Times animationTitleTimes = Title.Times.times(
                Duration.ZERO,
                clampedMillis(titles, "animation-stay-ms", 30000, 100),
                Duration.ZERO);
        List<Title> waitingTitles = titleFrames(
                titles, "waiting", "sent-to-limbo", DEFAULT_WAITING_TITLES, animationTitleTimes);
        List<Title> connectingTitles = titleFrames(
                titles, "connecting", "reconnecting", DEFAULT_CONNECTING_TITLES, animationTitleTimes);

        Section waitingSound = sounds.section("waiting");
        Section connectingSound = sounds.section("connecting");
        Section music = root.section("music");

        return new FailoverConfig(
                root.string("limbo-server", "limbo"),
                Set.copyOf(servers),
                Map.copyOf(serverNames),
                new FailoverConfig.Recovery(
                        clampedMillis(recovery, "ping-interval-ms", 2000, 100),
                        Math.max(1, recovery.integer("pings-to-ready", 3)),
                        clampedMillis(recovery, "grace-period-ms", 5000, 0),
                        clampedMillis(recovery, "transfer-interval-ms", 50, 1),
                        clampedMillis(recovery, "ping-timeout-ms", 2000, 100)),
                root.strings("shutdown-keywords", DEFAULT_SHUTDOWN_KEYWORDS),
                new FailoverConfig.Messages(
                        messages.component("sent-to-limbo", "<red>The server is temporarily unavailable. You will be moved back automatically when it returns."),
                        messages.component("reconnecting", "<green>The server is back online! Reconnecting..."),
                        notification(messages, titles, "connection-blocked",
                                "<red>This server is currently unavailable. Please try again in a moment.",
                                "<red><bold>Server unavailable</bold>", "<gray>Please try again in a moment", notificationTitleTimes),
                        clampedMillis(messages, "connection-blocked-cooldown-ms", 1500, 0)),
                new FailoverConfig.ActionBar(clampedMillis(actionBar, "interval-ms", 400, 50), frames),
                new FailoverConfig.TitleAnimation(
                        clampedMillis(titles, "interval-ms", 1000, 100),
                        clampedMillis(titles, "connecting-delay-ms", 2000, 0),
                        waitingTitles,
                        connectingTitles),
                new FailoverConfig.Sounds(
                        sound(waitingSound, "minecraft:entity.experience_orb.pickup", 0.5f, 1.0f),
                        waitingSound.bool("repeat", false),
                        sound(connectingSound, "minecraft:entity.player.levelup", 1.0f, 1.0f)),
                new FailoverConfig.Music(
                        music.string("file", "").trim(),
                        parseSource(music.string("source", "record"), Sound.Source.RECORD),
                        Math.max(0.0f, music.decimal("volume", 0.7f)),
                        music.bool("loop", true),
                        clampedMillis(music, "fade-out-ms", 2000, 0)));
    }

    private static Sound.Source parseSource(String raw, Sound.Source fallback) {
        try {
            return Sound.Source.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    private static Duration clampedMillis(Section section, String key, long fallback, long min) {
        long value = section.longValue(key, fallback);
        return Duration.ofMillis(Math.max(min, value));
    }

    private static Optional<Sound> sound(Section section, String fallbackName, float fallbackVolume, float fallbackPitch) {
        String name = section.string("name", fallbackName);
        if (name.isBlank()) {
            return Optional.empty();
        }

        Key key;
        try {
            key = Key.key(name);
        } catch (InvalidKeyException e) {
            LOGGER.warn("[Failover] Invalid sound key '{}', disabling sound: {}", name, e.getMessage());
            return Optional.empty();
        }

        Sound.Source source;
        try {
            source = Sound.Source.valueOf(section.string("source", "master").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            source = Sound.Source.MASTER;
        }
        return Optional.of(Sound.sound(
                key, source,
                Math.max(0.0f, section.decimal("volume", fallbackVolume)),
                Math.max(0.0f, section.decimal("pitch", fallbackPitch))));
    }

    private static List<Title> titleFrames(Section titles, String key, String legacyKey,
                                           List<TitleFrame> fallbacks, Title.Times times) {
        Object configured = titles.value(key);
        if (configured != null) {
            return parseTitleFrames(configured, times);
        }

        Object legacy = titles.value(legacyKey);
        if (legacy != null) {
            return parseTitleFrames(legacy, times);
        }

        return fallbacks.stream().map(frame -> title(frame.title(), frame.subtitle(), times)).toList();
    }

    private static List<Title> parseTitleFrames(Object configured, Title.Times times) {
        if (configured instanceof List<?> list) {
            return list.stream().map(Section::new).map(section -> title(section, times)).flatMap(Optional::stream).toList();
        }

        return title(new Section(configured), times).stream().toList();
    }

    private static Optional<Title> title(Section section, Title.Times times) {
        String heading = section.string("title", "");
        String subtitle = section.string("subtitle", "<gray>Please wait...");
        if (heading.isBlank() && subtitle.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(title(heading, subtitle, times));
    }

    private static Title title(String heading, String subtitle, Title.Times times) {
        return Title.title(MINI_MESSAGE.deserialize(heading), MINI_MESSAGE.deserialize(subtitle), times);
    }

    private static FailoverConfig.Notification notification(Section messages, Section titles, String key,
                                                            String fallback, String fallbackTitle,
                                                            String fallbackSubtitle, Title.Times times) {
        Section configuredTitle = titles.section(key);
        String heading = configuredTitle.string("title", fallbackTitle);
        String subtitle = configuredTitle.string("subtitle", fallbackSubtitle);
        Optional<Title> title = heading.isBlank() && subtitle.isBlank()
                ? Optional.empty()
                : Optional.of(title(heading, subtitle, times));
        return new FailoverConfig.Notification(messages.component(key, fallback), title);
    }

    private record TitleFrame(String title, String subtitle) {}

    /** One mapping of the YAML tree; anything that is not a mapping reads as empty. */
    private record Section(Map<String, Object> values) {

        @SuppressWarnings("unchecked")
        Section(Object node) {
            this(node instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of());
        }

        Section section(String key) {
            return new Section(values.get(key));
        }

        Object value(String key) {
            return values.get(key);
        }

        String string(String key, String fallback) {
            return values.get(key) instanceof String value ? value : fallback;
        }

        boolean bool(String key, boolean fallback) {
            return values.get(key) instanceof Boolean value ? value : fallback;
        }

        List<String> strings(String key, List<String> fallback) {
            if (!(values.get(key) instanceof List<?> list)) {
                return fallback;
            }
            return list.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .toList();
        }

        int integer(String key, int fallback) {
            return values.get(key) instanceof Number value ? value.intValue() : fallback;
        }

        long longValue(String key, long fallback) {
            return values.get(key) instanceof Number value ? value.longValue() : fallback;
        }

        float decimal(String key, float fallback) {
            return values.get(key) instanceof Number value ? value.floatValue() : fallback;
        }

        Component component(String key, String fallback) {
            return MINI_MESSAGE.deserialize(string(key, fallback));
        }
    }
}

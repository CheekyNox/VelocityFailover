package pl.blixy.velocityFailover.config;

import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigLoaderTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @TempDir
    Path directory;

    @Test
    void addsDefaultTitlesToExistingConfigs() throws IOException {
        writeConfig("""
                messages:
                  sent-to-limbo: "Waiting"
                  reconnecting: "Returning"
                  connection-blocked: "Offline"
                """);

        FailoverConfig config = ConfigLoader.load(directory);

        assertEquals("Waiting", PLAIN.serialize(config.messages().sentToLimbo()));
        assertEquals(3, config.titleAnimation().waitingFrames().size());
        assertEquals(3, config.titleAnimation().connectingFrames().size());
        assertEquals("Server unavailable.", PLAIN.serialize(config.titleAnimation().waitingFrames().getFirst().title()));
        assertEquals("Reconnecting.", PLAIN.serialize(config.titleAnimation().connectingFrames().getFirst().title()));
        assertEquals("Server unavailable", PLAIN.serialize(config.messages().connectionBlocked().title().orElseThrow().title()));
        assertEquals("minecraft:entity.experience_orb.pickup", config.sounds().waiting().orElseThrow().name().asString());
        assertEquals("minecraft:entity.player.levelup", config.sounds().connecting().orElseThrow().name().asString());
    }

    @Test
    void allowsDisablingADefaultTitleAndActionBar() throws IOException {
        writeConfig("""
                messages:
                  waiting-action-bar: ""
                sounds:
                  waiting:
                    name: ""
                titles:
                  sent-to-limbo:
                    title: ""
                    subtitle: ""
                """);

        FailoverConfig config = ConfigLoader.load(directory);

        assertTrue(config.titleAnimation().waitingFrames().isEmpty());
        assertEquals(3, config.titleAnimation().connectingFrames().size());
        assertTrue(config.actionBar().frames().isEmpty());
        assertTrue(config.sounds().waiting().isEmpty());
    }

    @Test
    void parsesTitlesAndTheirTimings() throws IOException {
        writeConfig("""
                titles:
                  interval-ms: 750
                  connecting-delay-ms: 2250
                  animation-stay-ms: 10000
                  fade-in-ms: 150
                  stay-ms: 1800
                  fade-out-ms: 350
                  waiting:
                    - title: "<red>Unavailable."
                      subtitle: "Please wait"
                    - title: "<red>Unavailable.."
                      subtitle: "Please wait"
                  connecting:
                    - title: "<green>Connecting"
                      subtitle: "Almost ready"
                  connection-blocked:
                    title: "<red>Blocked"
                    subtitle: "Try later"
                sounds:
                  waiting:
                    name: "minecraft:block.note_block.pling"
                    source: "player"
                    volume: 0.25
                    pitch: 1.5
                """);

        FailoverConfig config = ConfigLoader.load(directory);
        Title waitingTitle = config.titleAnimation().waitingFrames().getFirst();
        Title.Times animationTimes = waitingTitle.times();
        Title blockedTitle = config.messages().connectionBlocked().title().orElseThrow();
        Title.Times notificationTimes = blockedTitle.times();

        assertEquals(Duration.ofMillis(750), config.titleAnimation().interval());
        assertEquals(Duration.ofMillis(2250), config.titleAnimation().connectingDelay());
        assertEquals(2, config.titleAnimation().waitingFrames().size());
        assertEquals(1, config.titleAnimation().connectingFrames().size());
        assertEquals("Unavailable.", PLAIN.serialize(waitingTitle.title()));
        assertEquals("Please wait", PLAIN.serialize(waitingTitle.subtitle()));
        assertNotNull(animationTimes);
        assertEquals(Duration.ZERO, animationTimes.fadeIn());
        assertEquals(Duration.ofMillis(10000), animationTimes.stay());
        assertEquals(Duration.ZERO, animationTimes.fadeOut());
        assertNotNull(notificationTimes);
        assertEquals(Duration.ofMillis(150), notificationTimes.fadeIn());
        assertEquals(Duration.ofMillis(1800), notificationTimes.stay());
        assertEquals(Duration.ofMillis(350), notificationTimes.fadeOut());
        assertEquals("minecraft:block.note_block.pling", config.sounds().waiting().orElseThrow().name().asString());
        assertEquals(Sound.Source.PLAYER, config.sounds().waiting().orElseThrow().source());
        assertEquals(0.25f, config.sounds().waiting().orElseThrow().volume());
        assertEquals(1.5f, config.sounds().waiting().orElseThrow().pitch());
    }

    @Test
    void handlesInvalidSoundKeysAndClampsInvalidTimings() throws IOException {
        writeConfig("""
                recovery:
                  ping-interval-ms: 0
                  pings-to-ready: 0
                  transfer-interval-ms: -5
                  ping-timeout-ms: 10
                shutdown-keywords:
                  - "Server closed"
                  - 123
                sounds:
                  waiting:
                    name: "INVALID KEY WITH SPACES"
                    repeat: true
                action-bar:
                  interval-ms: 5
                titles:
                  interval-ms: 10
                """);

        FailoverConfig config = ConfigLoader.load(directory);

        assertEquals(Duration.ofMillis(100), config.recovery().pingInterval());
        assertEquals(1, config.recovery().pingsToReady());
        assertEquals(Duration.ofMillis(1), config.recovery().transferInterval());
        assertEquals(Duration.ofMillis(100), config.recovery().pingTimeout());
        assertEquals(Duration.ofMillis(50), config.actionBar().interval());
        assertEquals(Duration.ofMillis(100), config.titleAnimation().interval());
        assertEquals(1, config.shutdownKeywords().size());
        assertTrue(config.sounds().waiting().isEmpty());
        assertTrue(config.sounds().repeatWaiting());
    }

    @Test
    void parsesServerDisplayNamesAndFallsBackToServerId() throws IOException {
        writeConfig("""
                server-names:
                  lobby: "Лобби"
                  build: "Строительный"
                """);

        FailoverConfig config = ConfigLoader.load(directory);

        assertEquals("Лобби", config.displayName("lobby"));
        assertEquals("Строительный", config.displayName("build"));
        assertEquals("unknown", config.displayName("unknown"));
    }

    @Test
    void parsesMusicSettings() throws IOException {
        writeConfig("""
                music:
                  file: "Clocks.nbs"
                  source: "player"
                  volume: 0.45
                  loop: false
                  fade-out-ms: 3500
                """);

        FailoverConfig config = ConfigLoader.load(directory);

        assertEquals("Clocks.nbs", config.music().file());
        assertEquals(Sound.Source.PLAYER, config.music().source());
        assertEquals(0.45f, config.music().volume(), 0.001f);
        assertEquals(false, config.music().loop());
        assertEquals(Duration.ofMillis(3500), config.music().fadeOut());
    }

    private void writeConfig(String yaml) throws IOException {
        Files.writeString(directory.resolve("config.yml"), yaml);
    }
}

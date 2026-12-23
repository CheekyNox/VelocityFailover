package pl.blixy.velocityFailover.music;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Lightweight parser for Note Block Studio (.nbs) files supporting both classic (v0) and OpenNBS (v1-v5).
 * Only the 16 vanilla Minecraft note block instruments are emitted, so no resource pack is required.
 */
public final class NbsSong {

    private static final Key[] VANILLA_INSTRUMENTS = {
            Key.key("minecraft:block.note_block.harp"),
            Key.key("minecraft:block.note_block.bass"),
            Key.key("minecraft:block.note_block.basedrum"),
            Key.key("minecraft:block.note_block.snare"),
            Key.key("minecraft:block.note_block.hat"),
            Key.key("minecraft:block.note_block.guitar"),
            Key.key("minecraft:block.note_block.flute"),
            Key.key("minecraft:block.note_block.bell"),
            Key.key("minecraft:block.note_block.chime"),
            Key.key("minecraft:block.note_block.xylophone"),
            Key.key("minecraft:block.note_block.iron_xylophone"),
            Key.key("minecraft:block.note_block.cow_bell"),
            Key.key("minecraft:block.note_block.didgeridoo"),
            Key.key("minecraft:block.note_block.bit"),
            Key.key("minecraft:block.note_block.banjo"),
            Key.key("minecraft:block.note_block.pling")
    };

    private final String name;
    private final int length;
    private final int loopStartTick;
    private final Duration tickInterval;
    private final Map<Integer, List<Note>> notesByTick;

    private NbsSong(String name, int length, int loopStartTick, Duration tickInterval,
                    Map<Integer, List<Note>> notesByTick) {
        this.name = name;
        this.length = length;
        this.loopStartTick = loopStartTick;
        this.tickInterval = tickInterval;
        this.notesByTick = notesByTick;
    }

    public static NbsSong load(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        return parse(bytes);
    }

    public static NbsSong parse(byte[] bytes) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);

        int firstShort = readUnsignedShort(buf);
        int version;
        int songLength;
        if (firstShort == 0) {
            version = readUnsignedByte(buf);
            readUnsignedByte(buf); // vanillaInstrumentCount
            songLength = version >= 3 ? readUnsignedShort(buf) : 0;
        } else {
            version = 0;
            songLength = firstShort;
        }

        int layerCount = readUnsignedShort(buf);
        String name = readString(buf);
        readString(buf); // author
        readString(buf); // originalAuthor
        readString(buf); // description

        int rawTempo = readUnsignedShort(buf);
        double tps = Math.max(0.5, rawTempo / 100.0);
        Duration tickInterval = Duration.ofMillis(Math.max(10L, Math.round(1000.0 / tps)));

        readUnsignedByte(buf); // autoSave
        readUnsignedByte(buf); // autoSaveDuration
        readUnsignedByte(buf); // timeSignature
        readInt(buf); // minutesSpent
        readInt(buf); // leftClicks
        readInt(buf); // rightClicks
        readInt(buf); // noteBlocksAdded
        readInt(buf); // noteBlocksRemoved
        readString(buf); // midiOrSchematicName

        int loopStartTick = 0;
        if (version >= 4) {
            readUnsignedByte(buf); // loop
            readUnsignedByte(buf); // maxLoopCount
            loopStartTick = Math.max(0, readUnsignedShort(buf));
        }

        List<RawNote> rawNotes = new ArrayList<>();
        int maxTick = songLength;
        int tick = -1;
        while (buf.hasRemaining()) {
            int jumpTicks = readUnsignedShort(buf);
            if (jumpTicks == 0) {
                break;
            }
            tick += jumpTicks;
            if (tick > maxTick) {
                maxTick = tick;
            }

            int layer = -1;
            while (buf.hasRemaining()) {
                int jumpLayers = readUnsignedShort(buf);
                if (jumpLayers == 0) {
                    break;
                }
                layer += jumpLayers;
                int instrument = readUnsignedByte(buf);
                int key = readUnsignedByte(buf);
                int velocity = 100;
                int finePitch = 0;
                if (version >= 4) {
                    velocity = readUnsignedByte(buf);
                    readUnsignedByte(buf); // panning
                    finePitch = readShort(buf);
                }
                rawNotes.add(new RawNote(tick, layer, instrument, key, velocity, finePitch));
            }
        }

        Map<Integer, Float> layerVolumes = new HashMap<>();
        if (buf.hasRemaining()) {
            for (int i = 0; i < layerCount && buf.hasRemaining(); i++) {
                readString(buf); // layer name
                if (version >= 4 && buf.hasRemaining()) {
                    readUnsignedByte(buf); // locked
                }
                if (buf.hasRemaining()) {
                    layerVolumes.put(i, readUnsignedByte(buf) / 100.0f);
                }
                if (version >= 2 && buf.hasRemaining()) {
                    readUnsignedByte(buf); // stereo
                }
            }
        }

        Map<Integer, List<Note>> notesByTick = new HashMap<>();
        for (RawNote raw : rawNotes) {
            if (raw.instrument < 0 || raw.instrument >= VANILLA_INSTRUMENTS.length) {
                continue;
            }
            float layerVol = layerVolumes.getOrDefault(raw.layer, 1.0f);
            float volume = (raw.velocity / 100.0f) * layerVol;
            if (volume <= 0.0f) {
                continue;
            }
            double semitones = (raw.key - 45) + (raw.finePitch / 100.0);
            float pitch = (float) Math.max(0.5, Math.min(2.0, Math.pow(2.0, semitones / 12.0)));
            Key soundKey = VANILLA_INSTRUMENTS[raw.instrument];
            notesByTick.computeIfAbsent(raw.tick, _ -> new ArrayList<>())
                    .add(new Note(soundKey, volume, pitch));
        }

        return new NbsSong(name, maxTick, Math.min(loopStartTick, maxTick), tickInterval, notesByTick);
    }

    public String name() {
        return name;
    }

    public int length() {
        return length;
    }

    public int loopStartTick() {
        return loopStartTick;
    }

    public Duration tickInterval() {
        return tickInterval;
    }

    public List<Note> notesAt(int tick) {
        return notesByTick.getOrDefault(tick, List.of());
    }

    public record Note(Key sound, float volume, float pitch) {
        public Sound toSound(Sound.Source source, float masterVolume) {
            return Sound.sound(sound, source, Math.max(0.0f, volume * masterVolume), pitch);
        }
    }

    private record RawNote(int tick, int layer, int instrument, int key, int velocity, int finePitch) {}

    private static int readUnsignedByte(ByteBuffer buf) throws IOException {
        ensureRemaining(buf, 1);
        return Byte.toUnsignedInt(buf.get());
    }

    private static int readUnsignedShort(ByteBuffer buf) throws IOException {
        ensureRemaining(buf, 2);
        return Short.toUnsignedInt(buf.getShort());
    }

    private static short readShort(ByteBuffer buf) throws IOException {
        ensureRemaining(buf, 2);
        return buf.getShort();
    }

    private static int readInt(ByteBuffer buf) throws IOException {
        ensureRemaining(buf, 4);
        return buf.getInt();
    }

    private static String readString(ByteBuffer buf) throws IOException {
        int len = readInt(buf);
        if (len < 0) {
            throw new IOException("Invalid negative NBS string length: " + len);
        }
        ensureRemaining(buf, len);
        byte[] data = new byte[len];
        buf.get(data);
        return new String(data, StandardCharsets.UTF_8);
    }

    private static void ensureRemaining(ByteBuffer buf, int needed) throws IOException {
        if (buf.remaining() < needed) {
            throw new IOException("Unexpected end of NBS file (needed " + needed + " bytes, remaining " + buf.remaining() + ")");
        }
    }
}

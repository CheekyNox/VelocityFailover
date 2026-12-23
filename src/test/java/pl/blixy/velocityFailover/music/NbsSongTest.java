package pl.blixy.velocityFailover.music;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NbsSongTest {

    @Test
    void parsesClassicV0NbsSongAndLayerVolume() throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 4); // length (classic v0)
        buf.putShort((short) 1); // layers
        putString(buf, "TestSong");
        putString(buf, "Author");
        putString(buf, "Original");
        putString(buf, "Desc");
        buf.putShort((short) 1000); // 10.00 TPS -> 100ms
        buf.put((byte) 0); // autoSave
        buf.put((byte) 10); // autoSaveDuration
        buf.put((byte) 4); // timeSignature
        buf.putInt(0); // minutesSpent
        buf.putInt(0); // leftClicks
        buf.putInt(0); // rightClicks
        buf.putInt(0); // noteBlocksAdded
        buf.putInt(0); // noteBlocksRemoved
        putString(buf, ""); // midiName

        // Tick 0: jump 1 from -1 -> tick 0, jump 1 from -1 -> layer 0
        buf.putShort((short) 1);
        buf.putShort((short) 1);
        buf.put((byte) 0); // harp
        buf.put((byte) 45); // pitch 1.0
        buf.putShort((short) 0); // end layers

        // Tick 2: jump 2 from 0 -> tick 2, layer 0
        buf.putShort((short) 2);
        buf.putShort((short) 1);
        buf.put((byte) 1); // bass
        buf.put((byte) 57); // pitch 2.0
        buf.putShort((short) 0); // end layers
        buf.putShort((short) 0); // end ticks

        // Layer 0 metadata: volume 50%
        putString(buf, "Lead");
        buf.put((byte) 50);

        byte[] data = new byte[buf.position()];
        buf.flip();
        buf.get(data);

        NbsSong song = NbsSong.parse(data);
        assertEquals("TestSong", song.name());
        assertEquals(4, song.length());
        assertEquals(Duration.ofMillis(100), song.tickInterval());

        List<NbsSong.Note> tick0 = song.notesAt(0);
        assertEquals(1, tick0.size());
        assertEquals("minecraft:block.note_block.harp", tick0.getFirst().sound().asString());
        assertEquals(0.5f, tick0.getFirst().volume(), 0.001f);
        assertEquals(1.0f, tick0.getFirst().pitch(), 0.001f);

        assertTrue(song.notesAt(1).isEmpty());

        List<NbsSong.Note> tick2 = song.notesAt(2);
        assertEquals(1, tick2.size());
        assertEquals("minecraft:block.note_block.bass", tick2.getFirst().sound().asString());
        assertEquals(2.0f, tick2.getFirst().pitch(), 0.001f);
    }

    @Test
    void parsesOpenNbsV4WithLoopAndVelocity() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteBuffer buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 0); // modern header marker
        buf.put((byte) 4); // version 4
        buf.put((byte) 16); // vanilla instruments
        buf.putShort((short) 10); // length
        buf.putShort((short) 1); // layers
        putString(buf, "Modern");
        putString(buf, "");
        putString(buf, "");
        putString(buf, "");
        buf.putShort((short) 500); // 5 TPS -> 200ms
        buf.put((byte) 0);
        buf.put((byte) 10);
        buf.put((byte) 4);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(0);
        putString(buf, "");
        buf.put((byte) 1); // loop
        buf.put((byte) 0); // maxLoopCount
        buf.putShort((short) 3); // loopStartTick

        buf.putShort((short) 1); // tick 0
        buf.putShort((short) 1); // layer 0
        buf.put((byte) 15); // pling
        buf.put((byte) 33); // pitch 0.5
        buf.put((byte) 80); // velocity
        buf.put((byte) 100); // panning
        buf.putShort((short) 0); // fine pitch
        buf.putShort((short) 0); // end layers
        buf.putShort((short) 0); // end ticks

        putString(buf, "Layer 1");
        buf.put((byte) 0); // unlocked
        buf.put((byte) 50); // volume 50%
        buf.put((byte) 100); // stereo

        byte[] data = new byte[buf.position()];
        buf.flip();
        buf.get(data);
        out.write(data);

        NbsSong song = NbsSong.parse(out.toByteArray());
        assertEquals("Modern", song.name());
        assertEquals(10, song.length());
        assertEquals(3, song.loopStartTick());
        assertEquals(Duration.ofMillis(200), song.tickInterval());
        assertEquals(1, song.notesAt(0).size());
        assertEquals("minecraft:block.note_block.pling", song.notesAt(0).getFirst().sound().asString());
        assertEquals(0.4f, song.notesAt(0).getFirst().volume(), 0.001f);
        assertEquals(0.5f, song.notesAt(0).getFirst().pitch(), 0.001f);
    }

    private static void putString(ByteBuffer buf, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        buf.putInt(bytes.length);
        buf.put(bytes);
    }
}

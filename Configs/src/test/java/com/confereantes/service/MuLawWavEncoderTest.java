package com.confereantes.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class MuLawWavEncoderTest {

    @Test
    void writesMonoPcmWavHeaderAndDecodedSamples() {
        byte[] wav = MuLawWavEncoder.toWav(new byte[] {(byte) 0xff, (byte) 0x00});

        assertEquals("RIFF", new String(wav, 0, 4, StandardCharsets.US_ASCII));
        assertEquals("WAVE", new String(wav, 8, 4, StandardCharsets.US_ASCII));
        assertEquals("data", new String(wav, 36, 4, StandardCharsets.US_ASCII));
        assertEquals(48, wav.length);
        assertEquals(8_000, littleEndianInt(wav, 24));
        assertEquals(16_000, littleEndianInt(wav, 28));
        assertEquals(4, littleEndianInt(wav, 40));
        assertEquals(0, littleEndianShort(wav, 44));
        assertTrue(littleEndianShort(wav, 46) < 0);
    }

    @Test
    void rejectsEmptyAudio() {
        assertThrows(IllegalArgumentException.class, () -> MuLawWavEncoder.toWav(new byte[0]));
    }

    private int littleEndianInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff)
                | ((bytes[offset + 1] & 0xff) << 8)
                | ((bytes[offset + 2] & 0xff) << 16)
                | ((bytes[offset + 3] & 0xff) << 24);
    }

    private int littleEndianShort(byte[] bytes, int offset) {
        return (short) ((bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8));
    }
}

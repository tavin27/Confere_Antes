package com.confereantes.service;

import java.io.ByteArrayOutputStream;

/** Converts Twilio's 8 kHz G.711 μ-law samples to a minimal PCM WAV in memory. */
public final class MuLawWavEncoder {

    private static final int SAMPLE_RATE = 8_000;
    private static final int WAV_HEADER_SIZE = 44;

    private MuLawWavEncoder() {
    }

    public static byte[] toWav(byte[] muLaw) {
        if (muLaw == null || muLaw.length == 0) {
            throw new IllegalArgumentException("O bloco de áudio μ-law está vazio");
        }

        int pcmBytes = Math.multiplyExact(muLaw.length, 2);
        ByteArrayOutputStream wav = new ByteArrayOutputStream(WAV_HEADER_SIZE + pcmBytes);
        writeAscii(wav, "RIFF");
        writeLittleEndianInt(wav, 36 + pcmBytes);
        writeAscii(wav, "WAVEfmt ");
        writeLittleEndianInt(wav, 16);
        writeLittleEndianShort(wav, 1); // PCM
        writeLittleEndianShort(wav, 1); // mono
        writeLittleEndianInt(wav, SAMPLE_RATE);
        writeLittleEndianInt(wav, SAMPLE_RATE * 2);
        writeLittleEndianShort(wav, 2);
        writeLittleEndianShort(wav, 16);
        writeAscii(wav, "data");
        writeLittleEndianInt(wav, pcmBytes);

        for (byte sample : muLaw) {
            int decoded = decodeMuLaw(sample);
            writeLittleEndianShort(wav, decoded);
        }
        return wav.toByteArray();
    }

    private static int decodeMuLaw(byte encoded) {
        int value = (~encoded) & 0xff;
        int sign = value & 0x80;
        int exponent = (value >>> 4) & 0x07;
        int mantissa = value & 0x0f;
        int magnitude = ((mantissa << 3) + 0x84) << exponent;
        magnitude -= 0x84;
        return sign == 0 ? magnitude : -magnitude;
    }

    private static void writeAscii(ByteArrayOutputStream out, String value) {
        out.writeBytes(value.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    private static void writeLittleEndianInt(ByteArrayOutputStream out, int value) {
        out.write(value & 0xff);
        out.write((value >>> 8) & 0xff);
        out.write((value >>> 16) & 0xff);
        out.write((value >>> 24) & 0xff);
    }

    private static void writeLittleEndianShort(ByteArrayOutputStream out, int value) {
        out.write(value & 0xff);
        out.write((value >>> 8) & 0xff);
    }
}

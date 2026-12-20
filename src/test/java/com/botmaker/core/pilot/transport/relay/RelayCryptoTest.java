// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The relay's end-to-end frame crypto. {@code relay-crypto-golden.json} is the contract with the phone: botmaker-pilot's
 * TypeScript tests read a byte-identical copy and must produce the same frames.
 */
class RelayCryptoTest {

    private static final String GOLDEN = "/relay-crypto-golden.json";
    private static final HexFormat HEX = HexFormat.of();

    private static final byte[] KEY = bytes(32, 0x00);
    private static final byte[] PHONE_SALT = bytes(16, 0x20);
    private static final byte[] PC_SALT = bytes(16, 0x40);

    private static byte[] bytes(int length, int first) {
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) out[i] = (byte) (first + i);
        return out;
    }

    private static JsonNode golden() throws IOException {
        try (InputStream in = RelayCryptoTest.class.getResourceAsStream(GOLDEN)) {
            if (in == null) throw new IOException("missing test resource " + GOLDEN);
            return new ObjectMapper().readTree(in);
        }
    }

    private static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static RelayCrypto pc() {
        return RelayCrypto.pcSide(KEY, PHONE_SALT, PC_SALT);
    }

    private static RelayCrypto phone() {
        return RelayCrypto.phoneSide(KEY, PHONE_SALT, PC_SALT);
    }

    @Test
    void goldenVectors() throws IOException {
        JsonNode g = golden();
        byte[] key = HEX.parseHex(g.get("key").asText());
        byte[] phoneSalt = HEX.parseHex(g.get("phoneSalt").asText());
        byte[] pcSalt = HEX.parseHex(g.get("pcSalt").asText());
        byte[] salt = new byte[32];
        System.arraycopy(phoneSalt, 0, salt, 0, 16);
        System.arraycopy(pcSalt, 0, salt, 16, 16);

        assertEquals(g.get("phoneToPcKey").asText(),
                HEX.formatHex(RelayCrypto.hkdf(key, salt, RelayCrypto.PHONE_TO_PC, 32)));
        assertEquals(g.get("pcToPhoneKey").asText(),
                HEX.formatHex(RelayCrypto.hkdf(key, salt, RelayCrypto.PC_TO_PHONE, 32)));

        RelayCrypto pc = RelayCrypto.pcSide(key, phoneSalt, pcSalt);
        RelayCrypto phone = RelayCrypto.phoneSide(key, phoneSalt, pcSalt);
        RelayCrypto pcReader = RelayCrypto.pcSide(key, phoneSalt, pcSalt);
        RelayCrypto phoneReader = RelayCrypto.phoneSide(key, phoneSalt, pcSalt);

        JsonNode toPhone = g.get("pcToPhone");
        JsonNode toPc = g.get("phoneToPc");
        assertEquals(3, toPhone.size());
        assertEquals(3, toPc.size());
        for (JsonNode f : toPhone) {
            byte kind = (byte) f.get("kind").asInt();
            byte[] payload = HEX.parseHex(f.get("payload").asText());
            byte[] frame = pc.seal(kind, payload);
            assertEquals(f.get("frame").asText(), HEX.formatHex(frame));
            RelayCrypto.Opened opened = phoneReader.open(HEX.parseHex(f.get("frame").asText()));
            assertEquals(kind, opened.kind());
            assertArrayEquals(payload, opened.payload());
        }
        for (JsonNode f : toPc) {
            byte kind = (byte) f.get("kind").asInt();
            byte[] payload = HEX.parseHex(f.get("payload").asText());
            byte[] frame = phone.seal(kind, payload);
            assertEquals(f.get("frame").asText(), HEX.formatHex(frame));
            RelayCrypto.Opened opened = pcReader.open(HEX.parseHex(f.get("frame").asText()));
            assertEquals(kind, opened.kind());
            assertArrayEquals(payload, opened.payload());
        }
    }

    @Test
    void roundTripBothWays() {
        RelayCrypto pc = pc();
        RelayCrypto phone = phone();
        for (int i = 0; i < 5; i++) {
            RelayCrypto.Opened a = phone.open(pc.seal(RelayCrypto.TEXT, text("to phone " + i)));
            assertEquals(RelayCrypto.TEXT, a.kind());
            assertArrayEquals(text("to phone " + i), a.payload());
            RelayCrypto.Opened b = pc.open(phone.seal(RelayCrypto.BINARY, new byte[]{(byte) i, 9}));
            assertEquals(RelayCrypto.BINARY, b.kind());
            assertArrayEquals(new byte[]{(byte) i, 9}, b.payload());
        }
    }

    @Test
    void tamperedFrameFails() {
        RelayCrypto pc = pc();
        byte[] frame = pc.seal(RelayCrypto.TEXT, text("{\"a\":1}"));
        for (int i = 0; i < frame.length; i++) {
            byte[] bad = frame.clone();
            bad[i] ^= 0x01;
            RelayCrypto phone = phone();
            assertThrows(RelayCryptoException.class, () -> phone.open(bad), "flipped byte " + i);
        }
    }

    @Test
    void replayedFrameFails() {
        RelayCrypto pc = pc();
        RelayCrypto phone = phone();
        byte[] frame = pc.seal(RelayCrypto.TEXT, text("once"));
        assertArrayEquals(text("once"), phone.open(frame).payload());
        assertThrows(RelayCryptoException.class, () -> phone.open(frame));
    }

    @Test
    void reorderedFramesFail() {
        RelayCrypto pc = pc();
        pc.seal(RelayCrypto.TEXT, text("first"));
        byte[] second = pc.seal(RelayCrypto.TEXT, text("second"));
        RelayCrypto phone = phone();
        assertThrows(RelayCryptoException.class, () -> phone.open(second));
    }

    @Test
    void directionsDiffer() {
        byte[] payload = text("same words");
        byte[] fromPc = pc().seal(RelayCrypto.TEXT, payload);
        byte[] fromPhone = phone().seal(RelayCrypto.TEXT, payload);
        assertFalse(Arrays.equals(fromPc, fromPhone));
        // A frame sent by the PC cannot be opened by a PC (it opens with the phone->pc key), nor the phone's by a phone.
        assertThrows(RelayCryptoException.class, () -> pc().open(fromPc));
        assertThrows(RelayCryptoException.class, () -> phone().open(fromPhone));
        // And each is good for the other side.
        assertArrayEquals(payload, phone().open(fromPc).payload());
        assertArrayEquals(payload, pc().open(fromPhone).payload());
    }

    @Test
    void emptyPayloadIsSeventeenBytes() {
        byte[] frame = pc().seal(RelayCrypto.BINARY, new byte[0]);
        assertEquals(17, frame.length);
        RelayCrypto.Opened opened = phone().open(frame);
        assertEquals(RelayCrypto.BINARY, opened.kind());
        assertEquals(0, opened.payload().length);
    }

    /** RFC 5869 appendix A.1: the key-derivation helper against the published SHA-256 vector. */
    @Test
    void hkdfRfc5869Case1() {
        byte[] ikm = new byte[22];
        Arrays.fill(ikm, (byte) 0x0b);
        byte[] salt = HEX.parseHex("000102030405060708090a0b0c");
        byte[] info = HEX.parseHex("f0f1f2f3f4f5f6f7f8f9");
        byte[] okm = RelayCrypto.hkdf(ikm, salt, info, 42);
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
                HEX.formatHex(okm));
    }

    @Test
    void shortFrameFails() {
        for (int length : new int[]{0, 1, 16}) {
            RelayCrypto phone = phone();
            assertThrows(RelayCryptoException.class, () -> phone.open(new byte[length]), "length " + length);
        }
    }

    @Test
    void deadAfterFailure() {
        RelayCrypto pc = pc();
        RelayCrypto phone = phone();
        byte[] good = pc.seal(RelayCrypto.TEXT, text("fine"));
        byte[] bad = good.clone();
        bad[0] ^= 0x01;
        assertThrows(RelayCryptoException.class, () -> phone.open(bad));
        // The genuine frame, which would have opened, is refused now; and so is sealing.
        assertThrows(RelayCryptoException.class, () -> phone.open(good));
        assertThrows(RelayCryptoException.class, () -> phone.seal(RelayCrypto.TEXT, text("x")));
    }

    @Test
    void receiveCounterAdvancesOnlyOnSuccess() {
        RelayCrypto pc = pc();
        RelayCrypto phone = phone();
        byte[] first = pc.seal(RelayCrypto.TEXT, text("one"));
        byte[] second = pc.seal(RelayCrypto.TEXT, text("two"));
        assertArrayEquals(text("one"), phone.open(first).payload());
        assertArrayEquals(text("two"), phone.open(second).payload());
    }

    @Test
    void badKindRefused() {
        RelayCrypto pc = pc();
        assertThrows(IllegalArgumentException.class, () -> pc.seal((byte) 3, text("x")));
        assertThrows(IllegalArgumentException.class, () -> pc.seal((byte) -1, text("x")));
        // A refused seal consumed nothing: the next frame is still the first one.
        assertArrayEquals(text("ok"), phone().open(pc.seal(RelayCrypto.TEXT, text("ok"))).payload());
    }

    @Test
    void closeKindRoundTrips() {
        byte[] notice = text("{\"code\":1008,\"reason\":\"disconnected on the computer\"}");
        RelayCrypto.Opened opened = phone().open(pc().seal(RelayCrypto.CLOSE, notice));
        assertEquals(RelayCrypto.CLOSE, opened.kind());
        assertArrayEquals(notice, opened.payload());
    }

    @Test
    void badKindInsideAGenuineFrameFails() {
        // A peer that sealed kind 7 (a buggy or hostile phone): the tag is good, the kind is not.
        // Built by hand with a raw Cipher: the pc->phone key, counter 0, kind 7.
        byte[] plain = new byte[]{7, 'x'};
        byte[] frame;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(pcToPhoneKey(), "AES"),
                    new GCMParameterSpec(128, RelayCrypto.nonce(0)));
            frame = cipher.doFinal(plain);
        } catch (GeneralSecurityException e) {
            throw new AssertionError(e);
        }
        RelayCrypto phone = phone();
        assertThrows(RelayCryptoException.class, () -> phone.open(frame));
        assertThrows(RelayCryptoException.class, () -> phone.seal(RelayCrypto.TEXT, text("y")));
    }

    @Test
    void nullFrameIsAFailure() {
        RelayCrypto phone = phone();
        byte[] good = pc().seal(RelayCrypto.TEXT, text("fine"));
        assertThrows(RelayCryptoException.class, () -> phone.open(null));
        assertThrows(RelayCryptoException.class, () -> phone.open(good));
    }

    private static byte[] salts() {
        byte[] salt = new byte[32];
        System.arraycopy(PHONE_SALT, 0, salt, 0, 16);
        System.arraycopy(PC_SALT, 0, salt, 16, 16);
        return salt;
    }

    private static byte[] pcToPhoneKey() {
        return RelayCrypto.hkdf(KEY, salts(), RelayCrypto.PC_TO_PHONE, 32);
    }

    private static byte[] phoneToPcKey() {
        return RelayCrypto.hkdf(KEY, salts(), RelayCrypto.PHONE_TO_PC, 32);
    }

    /** The golden file's infos and nonces are the class's own constants and counters, not just the frames they make. */
    @Test
    void goldenInfosAndNoncesMatchTheClass() throws IOException {
        JsonNode g = golden();
        assertEquals("botmaker-relay v1 phone->pc", g.get("phoneToPcInfo").asText());
        assertEquals("botmaker-relay v1 pc->phone", g.get("pcToPhoneInfo").asText());
        assertArrayEquals(RelayCrypto.PHONE_TO_PC, g.get("phoneToPcInfo").asText().getBytes(StandardCharsets.US_ASCII));
        assertArrayEquals(RelayCrypto.PC_TO_PHONE, g.get("pcToPhoneInfo").asText().getBytes(StandardCharsets.US_ASCII));
        for (String direction : new String[]{"pcToPhone", "phoneToPc"}) {
            JsonNode frames = g.get(direction);
            for (int counter = 0; counter < frames.size(); counter++) {
                String nonce = frames.get(counter).get("nonce").asText();
                assertEquals(HEX.formatHex(RelayCrypto.nonce(counter)), nonce, direction + " frame " + counter);
                assertEquals(24, nonce.length());
            }
        }
        assertEquals("000000000102030405060708", HEX.formatHex(RelayCrypto.nonce(0x0102030405060708L)));
    }

    @Test
    void badLengthsRefused() {
        assertThrows(IllegalArgumentException.class, () -> RelayCrypto.pcSide(new byte[31], PHONE_SALT, PC_SALT));
        assertThrows(IllegalArgumentException.class, () -> RelayCrypto.pcSide(new byte[33], PHONE_SALT, PC_SALT));
        assertThrows(IllegalArgumentException.class, () -> RelayCrypto.pcSide(KEY, new byte[15], PC_SALT));
        assertThrows(IllegalArgumentException.class, () -> RelayCrypto.pcSide(KEY, PHONE_SALT, new byte[17]));
        assertThrows(IllegalArgumentException.class, () -> RelayCrypto.phoneSide(new byte[0], PHONE_SALT, PC_SALT));
        assertThrows(IllegalArgumentException.class, () -> RelayCrypto.phoneSide(KEY, new byte[0], PC_SALT));
        assertThrows(IllegalArgumentException.class, () -> RelayCrypto.phoneSide(KEY, PHONE_SALT, new byte[0]));
    }

    @Test
    void messagesNeverCarryKeyBytes() {
        RelayCryptoException e = assertThrows(RelayCryptoException.class, () -> phone().open(new byte[3]));
        assertFalse(e.getMessage().contains(HEX.formatHex(KEY)));
        assertFalse(phone().toString().contains(HEX.formatHex(KEY)));
    }

    @Test
    void counterExhaustionRefused() {
        RelayCrypto pc = new RelayCrypto(pcToPhoneKey(), phoneToPcKey(), Long.MAX_VALUE - 1, 0);
        pc.seal(RelayCrypto.TEXT, text("last"));
        assertThrows(RelayCryptoException.class, () -> pc.seal(RelayCrypto.TEXT, text("one too many")));

        RelayCrypto phone = new RelayCrypto(phoneToPcKey(), pcToPhoneKey(), 0, Long.MAX_VALUE);
        assertThrows(RelayCryptoException.class, () -> phone.open(new byte[17]));
        assertThrows(IllegalArgumentException.class, () -> new RelayCrypto(KEY, KEY, -1, 0));
    }

    @Test
    void oneThreadSealsWhileAnotherOpens() throws Exception {
        RelayCrypto pc = pc();
        RelayCrypto phone = phone();
        byte[][] toPhone = new byte[200][];
        for (int i = 0; i < toPhone.length; i++) toPhone[i] = pc.seal(RelayCrypto.BINARY, new byte[]{(byte) i});
        byte[][] fromPhone = new byte[200][];
        Thread sender = new Thread(() -> {
            for (int i = 0; i < fromPhone.length; i++) fromPhone[i] = phone.seal(RelayCrypto.BINARY, new byte[]{(byte) i});
        });
        sender.start();
        for (int i = 0; i < toPhone.length; i++) assertEquals((byte) i, phone.open(toPhone[i]).payload()[0]);
        sender.join();
        for (int i = 0; i < fromPhone.length; i++) assertEquals((byte) i, pc.open(fromPhone[i]).payload()[0]);
    }
}

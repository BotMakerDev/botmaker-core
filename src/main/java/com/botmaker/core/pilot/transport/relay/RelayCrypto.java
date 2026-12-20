// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KDF;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.HKDFParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Objects;

/**
 * The end-to-end encryption of one relay connection, between the PC and the phone; the relay only forwards bytes.
 *
 * <p>Keys: HKDF-SHA256 with the relay key as input, {@code phoneSalt ‖ pcSalt} (16 + 16 bytes, both sent in the clear
 * as the first messages) as salt, and the info {@code "botmaker-relay v1 phone->pc"} or {@code "... pc->phone"}, 32
 * bytes out; one key per direction.
 *
 * <p>A frame is AES-256-GCM (128-bit tag, no AAD) of {@code kind ‖ payload}, sent as {@code ciphertext ‖ tag}. The
 * nonce is not sent: it is 4 zero bytes ‖ the 8-byte big-endian count of frames already sent in that direction. Both
 * sides count, so a replayed, dropped or reordered frame fails its tag. {@code kind} is 0 (text), 1 (binary) or
 * 2 (close: the UTF-8 JSON {@code {"code":<int>,"reason":"<text>"}} of the far socket's close, ruling R15).
 *
 * <p>Any failure to open ends this instance: every later call throws {@link RelayCryptoException}, because the
 * connection ends. The receive count advances only on success.
 *
 * <p><b>Threads:</b> neither {@link #seal} nor {@link #open} is thread-safe. A connection uses one sender thread and
 * one receiver thread; the two directions share nothing but the "dead" flag, so one thread may seal while another
 * opens.
 */
final class RelayCrypto {

    static final byte TEXT = 0;
    static final byte BINARY = 1;
    /** The end of the pipe, with the close code and reason of the socket behind it (R15). */
    static final byte CLOSE = 2;

    static final byte[] PHONE_TO_PC = "botmaker-relay v1 phone->pc".getBytes(StandardCharsets.US_ASCII);
    static final byte[] PC_TO_PHONE = "botmaker-relay v1 pc->phone".getBytes(StandardCharsets.US_ASCII);

    private static final int KEY_BYTES = 32;
    private static final int SALT_BYTES = 16;
    private static final int TAG_BYTES = 16;
    private static final int NONCE_BYTES = 12;
    /** The counts stop here (2^63 - 1): never reached in practice, but defined. */
    private static final long LIMIT = Long.MAX_VALUE;

    /** What {@link #open} gives back: the kind byte and the payload after it. */
    record Opened(byte kind, byte[] payload) {
    }

    private final SecretKeySpec sendKey;
    private final SecretKeySpec receiveKey;
    private long sendCount;
    private long receiveCount;
    private volatile boolean dead;

    private RelayCrypto(byte[] sendKey, byte[] receiveKey) {
        this(sendKey, receiveKey, 0, 0);
    }

    /** Starts at the given counts: for tests only (the counter limit); the factories always start at 0. */
    RelayCrypto(byte[] sendKey, byte[] receiveKey, long sendCount, long receiveCount) {
        if (sendCount < 0 || receiveCount < 0) throw new IllegalArgumentException("a counter cannot be negative");
        this.sendKey = new SecretKeySpec(sendKey, "AES");
        this.receiveKey = new SecretKeySpec(receiveKey, "AES");
        this.sendCount = sendCount;
        this.receiveCount = receiveCount;
    }

    /** The PC's end: seals with the pc->phone key, opens with the phone->pc key. */
    static RelayCrypto pcSide(byte[] key, byte[] phoneSalt, byte[] pcSalt) {
        byte[][] keys = keys(key, phoneSalt, pcSalt);
        return new RelayCrypto(keys[1], keys[0]);
    }

    /** The phone's end: seals with the phone->pc key, opens with the pc->phone key. */
    static RelayCrypto phoneSide(byte[] key, byte[] phoneSalt, byte[] pcSalt) {
        byte[][] keys = keys(key, phoneSalt, pcSalt);
        return new RelayCrypto(keys[0], keys[1]);
    }

    /** {@code [phone->pc, pc->phone]}. */
    private static byte[][] keys(byte[] key, byte[] phoneSalt, byte[] pcSalt) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(phoneSalt, "phoneSalt");
        Objects.requireNonNull(pcSalt, "pcSalt");
        if (key.length != KEY_BYTES) throw new IllegalArgumentException("relay key must be " + KEY_BYTES + " bytes");
        if (phoneSalt.length != SALT_BYTES) throw new IllegalArgumentException("phone salt must be " + SALT_BYTES + " bytes");
        if (pcSalt.length != SALT_BYTES) throw new IllegalArgumentException("pc salt must be " + SALT_BYTES + " bytes");
        byte[] salt = new byte[SALT_BYTES * 2];
        System.arraycopy(phoneSalt, 0, salt, 0, SALT_BYTES);
        System.arraycopy(pcSalt, 0, salt, SALT_BYTES, SALT_BYTES);
        return new byte[][]{hkdf(key, salt, PHONE_TO_PC, KEY_BYTES), hkdf(key, salt, PC_TO_PHONE, KEY_BYTES)};
    }

    /** HKDF-SHA256 (RFC 5869) extract-then-expand: {@code length} bytes from {@code ikm}, {@code salt} and {@code info}. */
    static byte[] hkdf(byte[] ikm, byte[] salt, byte[] info, int length) {
        try {
            KDF kdf = KDF.getInstance("HKDF-SHA256");
            return kdf.deriveData(HKDFParameterSpec.ofExtract().addIKM(ikm).addSalt(salt).thenExpand(info, length));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HKDF-SHA256 is missing from this JDK", e);
        }
    }

    /**
     * Seals one frame: {@code ciphertext ‖ tag} of {@code kind ‖ payload}.
     *
     * @throws IllegalArgumentException if {@code kind} is not {@link #TEXT}, {@link #BINARY} or {@link #CLOSE} (nothing
     *                                  is used up)
     * @throws RelayCryptoException     if this instance is dead or the send count is exhausted
     */
    byte[] seal(byte kind, byte[] payload) {
        if (!known(kind)) throw new IllegalArgumentException("unknown frame kind " + kind);
        Objects.requireNonNull(payload, "payload");
        requireAlive();
        if (sendCount >= LIMIT) {
            dead = true;
            throw new RelayCryptoException("send counter exhausted");
        }
        byte[] plain = new byte[1 + payload.length];
        plain[0] = kind;
        System.arraycopy(payload, 0, plain, 1, payload.length);
        byte[] frame;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, sendKey, new GCMParameterSpec(TAG_BYTES * 8, nonce(sendCount)));
            frame = cipher.doFinal(plain);
        } catch (GeneralSecurityException e) {
            dead = true;
            throw new RelayCryptoException("could not seal a frame", e);
        }
        sendCount++;
        return frame;
    }

    /**
     * Opens the next frame of the other direction.
     *
     * @throws RelayCryptoException on a wrong tag (tampered, replayed, reordered or dropped frame), a frame shorter
     *                              than 17 bytes, a kind that is not 0 or 1, an exhausted count, or a dead instance;
     *                              the instance is dead from then on
     */
    Opened open(byte[] frame) {
        requireAlive();
        if (frame == null) throw fail("no frame");
        if (frame.length < 1 + TAG_BYTES) throw fail("frame too short");
        if (receiveCount >= LIMIT) throw fail("receive counter exhausted");
        byte[] plain;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, receiveKey, new GCMParameterSpec(TAG_BYTES * 8, nonce(receiveCount)));
            plain = cipher.doFinal(frame);
        } catch (AEADBadTagException e) {
            throw fail("frame did not authenticate");
        } catch (GeneralSecurityException e) {
            throw fail("frame could not be opened");
        }
        byte kind = plain[0];
        if (!known(kind)) throw fail("unknown frame kind");
        receiveCount++;
        byte[] payload = new byte[plain.length - 1];
        System.arraycopy(plain, 1, payload, 0, payload.length);
        return new Opened(kind, payload);
    }

    private static boolean known(byte kind) {
        return kind == TEXT || kind == BINARY || kind == CLOSE;
    }

    private RelayCryptoException fail(String why) {
        dead = true;
        return new RelayCryptoException(why);
    }

    private void requireAlive() {
        if (dead) throw new RelayCryptoException("relay crypto ended after a failure");
    }

    /** 4 zero bytes ‖ the count, 8 bytes big-endian. */
    static byte[] nonce(long count) {
        byte[] nonce = new byte[NONCE_BYTES];
        for (int i = 0; i < 8; i++) nonce[NONCE_BYTES - 1 - i] = (byte) (count >>> (8 * i));
        return nonce;
    }

    @Override
    public String toString() {
        return "RelayCrypto[" + (dead ? "ended" : "live") + "]";
    }
}

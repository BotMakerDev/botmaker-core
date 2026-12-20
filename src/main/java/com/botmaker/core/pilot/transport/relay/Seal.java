// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.XECPrivateKey;
import java.security.interfaces.XECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.security.spec.XECPrivateKeySpec;
import java.security.spec.XECPublicKeySpec;
import java.util.Arrays;
import java.util.Objects;

/**
 * Seals a Pilot pairing to a phone's X25519 device key, so only that phone opens it, and computes the 6-digit check
 * code both screens show so the user can tell the PC and the phone talk about the same key.
 *
 * <p>Construction (fixed; the phone's TypeScript does the same, see {@code seal-golden.json}): a fresh ephemeral X25519
 * key {@code e}; {@code shared = X25519(e, devicePub)}; {@code key = HKDF-SHA256(ikm = shared, salt = ePub ‖ devicePub,
 * info = "botmaker-seal-v1", 32 bytes)}; AES-256-GCM (128-bit tag, no AAD) with a 12-byte zero nonce, which is safe
 * because the key is single-use (a new ephemeral key per seal). {@code blob = ePub (32) ‖ ciphertext ‖ tag (16)}.
 *
 * <p>Check code, commit then reveal: the phone sends {@link #commit} of its key and a random salt, the PC answers with
 * a random nonce, then the phone reveals key and salt and both sides show {@link #checkCode}. Computed from the key
 * alone, the code could be ground by a relay that swaps in its own key.
 *
 * <p>Public keys travel as the raw 32 bytes of RFC 7748 (the little-endian u-coordinate), which is what WebCrypto
 * and noble give the phone. Nothing here logs or puts key or plaintext bytes in a message.
 */
final class Seal {

    static final int KEY_BYTES = 32;
    private static final int TAG_BYTES = 16;
    private static final byte[] INFO = "botmaker-seal-v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] COMMIT_TAG = "botmaker-commit-v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CHECK_TAG = "botmaker-check-v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ZERO_NONCE = new byte[12];
    /** The X25519 base point: u = 9. */
    private static final byte[] BASE_POINT = new byte[KEY_BYTES];

    static {
        BASE_POINT[0] = 9;
    }

    private Seal() {
    }

    /** A new X25519 key pair (the phone makes its own; the PC side uses this for tests and tools). */
    static KeyPair deviceKeys() {
        try {
            return KeyPairGenerator.getInstance("X25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("X25519 is missing from this JDK", e);
        }
    }

    /**
     * Seals {@code plaintext} to the device key with a fresh ephemeral key.
     *
     * @return {@code ePub ‖ ciphertext ‖ tag}
     * @throws IllegalArgumentException if the device key is not 32 bytes or is a point with no usable shared secret
     */
    static byte[] seal(byte[] devicePublicRaw32, byte[] plaintext) {
        return sealWith(deviceKeys(), devicePublicRaw32, plaintext);
    }

    /** As {@link #seal}, with the ephemeral private key given (raw 32 bytes): for the golden file and its test only. */
    static byte[] sealWithEphemeral(byte[] ephemeralPrivateRaw32, byte[] devicePublicRaw32, byte[] plaintext) {
        byte[] ephemeralPublic = publicFromPrivate(ephemeralPrivateRaw32);
        KeyPair ephemeral = new KeyPair(publicKey(ephemeralPublic), privateKey(ephemeralPrivateRaw32));
        return sealWith(ephemeral, devicePublicRaw32, plaintext);
    }

    private static byte[] sealWith(KeyPair ephemeral, byte[] devicePublicRaw32, byte[] plaintext) {
        Objects.requireNonNull(plaintext, "plaintext");
        requireRaw(devicePublicRaw32, "device public key");
        byte[] ephemeralPublic = rawPublic(ephemeral.getPublic());
        byte[] shared;
        try {
            shared = agree(ephemeral.getPrivate(), devicePublicRaw32);
        } catch (RelayCryptoException e) {
            throw new IllegalArgumentException("device public key has no usable shared secret", e);
        }
        byte[] key = deriveKey(shared, ephemeralPublic, devicePublicRaw32);
        byte[] ciphertext;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BYTES * 8, ZERO_NONCE));
            ciphertext = cipher.doFinal(plaintext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("could not seal", e);
        }
        byte[] blob = new byte[KEY_BYTES + ciphertext.length];
        System.arraycopy(ephemeralPublic, 0, blob, 0, KEY_BYTES);
        System.arraycopy(ciphertext, 0, blob, KEY_BYTES, ciphertext.length);
        return blob;
    }

    /**
     * Opens a blob with the device's private key.
     *
     * @param devicePublicRaw32 the device's own public key: it is part of the key derivation
     * @throws RelayCryptoException if the blob is too short, was changed, or was sealed to another key
     */
    static byte[] open(PrivateKey devicePrivate, byte[] devicePublicRaw32, byte[] blob) {
        requireRaw(devicePublicRaw32, "device public key");
        if (blob == null || blob.length < KEY_BYTES + TAG_BYTES) throw new RelayCryptoException("sealed blob too short");
        byte[] ephemeralPublic = Arrays.copyOfRange(blob, 0, KEY_BYTES);
        byte[] shared = agree(devicePrivate, ephemeralPublic);
        byte[] key = deriveKey(shared, ephemeralPublic, devicePublicRaw32);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BYTES * 8, ZERO_NONCE));
            return cipher.doFinal(blob, KEY_BYTES, blob.length - KEY_BYTES);
        } catch (GeneralSecurityException e) {
            throw new RelayCryptoException("sealed blob did not authenticate");
        }
    }

    /**
     * The phone's commitment, sent before it sees the PC's nonce: {@code SHA-256("botmaker-commit-v1" ‖ devicePub ‖
     * salt)}. A relay that swaps the device key must commit before it knows the nonce, so it cannot grind a key that
     * gives the same {@link #checkCode}.
     */
    static byte[] commit(byte[] devicePublicRaw32, byte[] salt32) {
        requireRaw(devicePublicRaw32, "device public key");
        requireRaw(salt32, "salt");
        return sha256(COMMIT_TAG, devicePublicRaw32, salt32);
    }

    /**
     * The 6 digits both screens show once the phone has revealed key and salt:
     * {@code uint32_be(SHA-256("botmaker-check-v1" ‖ devicePub ‖ salt ‖ nonce)[0..4]) mod 1_000_000}, zero-padded.
     */
    static String checkCode(byte[] devicePublicRaw32, byte[] salt32, byte[] nonce32) {
        requireRaw(devicePublicRaw32, "device public key");
        requireRaw(salt32, "salt");
        requireRaw(nonce32, "nonce");
        byte[] hash = sha256(CHECK_TAG, devicePublicRaw32, salt32, nonce32);
        long value = ((hash[0] & 0xFFL) << 24) | ((hash[1] & 0xFFL) << 16) | ((hash[2] & 0xFFL) << 8) | (hash[3] & 0xFFL);
        return String.format("%06d", value % 1_000_000L);
    }

    // ---- raw 32-byte keys (RFC 7748, little-endian u) <-> JDK keys ----

    /** The 32 raw bytes of an X25519 public key. */
    static byte[] rawPublic(PublicKey key) {
        BigInteger u = ((XECPublicKey) key).getU();
        byte[] out = new byte[KEY_BYTES];
        byte[] big = u.toByteArray(); // big-endian, shorter than 32 bytes for a small u, or with a leading zero sign byte
        for (int i = 0; i < KEY_BYTES && i < big.length; i++) out[i] = big[big.length - 1 - i];
        return out;
    }

    /** The JDK public key of 32 raw bytes (the unused top bit is masked, as RFC 7748 says). */
    static PublicKey publicKey(byte[] raw32) {
        requireRaw(raw32, "public key");
        byte[] bigEndian = new byte[KEY_BYTES];
        for (int i = 0; i < KEY_BYTES; i++) bigEndian[KEY_BYTES - 1 - i] = raw32[i];
        bigEndian[0] &= 0x7f;
        try {
            return KeyFactory.getInstance("XDH")
                    .generatePublic(new XECPublicKeySpec(NamedParameterSpec.X25519, new BigInteger(1, bigEndian)));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("not an X25519 public key");
        }
    }

    /** The 32 raw bytes of an X25519 private key (its RFC 7748 scalar). */
    static byte[] rawPrivate(PrivateKey key) {
        return ((XECPrivateKey) key).getScalar().orElseThrow(() -> new IllegalArgumentException("private key has no scalar"));
    }

    /** The JDK private key of 32 raw bytes. */
    static PrivateKey privateKey(byte[] raw32) {
        requireRaw(raw32, "private key");
        try {
            return KeyFactory.getInstance("XDH").generatePrivate(new XECPrivateKeySpec(NamedParameterSpec.X25519, raw32.clone()));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("not an X25519 private key");
        }
    }

    /** The public key of a private scalar: {@code X25519(scalar, 9)}. */
    static byte[] publicFromPrivate(byte[] privateRaw32) {
        return agree(privateKey(privateRaw32), BASE_POINT);
    }

    // ---- internals ----

    private static byte[] agree(PrivateKey own, byte[] peerPublicRaw32) {
        try {
            KeyAgreement agreement = KeyAgreement.getInstance("X25519");
            agreement.init(own);
            agreement.doPhase(publicKey(peerPublicRaw32), true);
            return agreement.generateSecret();
        } catch (GeneralSecurityException e) {
            throw new RelayCryptoException("no usable shared secret");
        }
    }

    private static byte[] deriveKey(byte[] shared, byte[] ephemeralPublic, byte[] devicePublic) {
        byte[] salt = new byte[KEY_BYTES * 2];
        System.arraycopy(ephemeralPublic, 0, salt, 0, KEY_BYTES);
        System.arraycopy(devicePublic, 0, salt, KEY_BYTES, KEY_BYTES);
        return RelayCrypto.hkdf(shared, salt, INFO, KEY_BYTES);
    }

    private static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (byte[] part : parts) digest.update(part);
            return digest.digest();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is missing from this JDK", e);
        }
    }

    private static void requireRaw(byte[] raw, String what) {
        if (raw == null || raw.length != KEY_BYTES) throw new IllegalArgumentException(what + " must be " + KEY_BYTES + " bytes");
    }
}

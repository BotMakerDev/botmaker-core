// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sealing a pairing to a phone's X25519 device key. {@code seal-golden.json} is the contract with the phone: the
 * TypeScript app opens the same blob and must get the same plaintext and check code.
 *
 * <p>The golden keys are the RFC 7748 section 6.1 test vectors (device = Bob, ephemeral = Alice), so the raw public
 * keys are proven by a source outside this code.
 */
class SealTest {

    private static final String GOLDEN = "/seal-golden.json";
    private static final HexFormat HEX = HexFormat.of();
    private static final ObjectMapper JSON = new ObjectMapper();

    // RFC 7748 6.1
    private static final String BOB_PRIVATE = "5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb";
    private static final String BOB_PUBLIC = "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f";
    private static final String ALICE_PRIVATE = "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a";
    private static final String ALICE_PUBLIC = "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a";

    private static final String PLAINTEXT = "{\"pcId\":\"pc-golden-0001\",\"t\":\"golden-token\",\"k\":\"golden-key\"}";

    /** Obviously-test values: 32 bytes of 0x01 and of 0x02. */
    private static final byte[] SALT = filled(0x01);
    private static final byte[] NONCE = filled(0x02);
    private static final String COMMIT = "63e8f1db39264e07cd8fb740f756a922deafa4aab03d68d0c25c5ccb713dcd71";

    private static byte[] filled(int value) {
        byte[] out = new byte[32];
        Arrays.fill(out, (byte) value);
        return out;
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void rawPublicKeyRoundTrips() {
        byte[] raw = HEX.parseHex(BOB_PUBLIC);
        assertEquals(32, raw.length);
        assertArrayEquals(raw, Seal.rawPublic(Seal.publicKey(raw)));
        // the RFC vector: Bob's public key is X25519(bobPrivate, 9)
        assertArrayEquals(raw, Seal.publicFromPrivate(HEX.parseHex(BOB_PRIVATE)));
        assertArrayEquals(HEX.parseHex(ALICE_PUBLIC), Seal.publicFromPrivate(HEX.parseHex(ALICE_PRIVATE)));

        KeyPair fresh = Seal.deviceKeys();
        byte[] freshRaw = Seal.rawPublic(fresh.getPublic());
        assertEquals(32, freshRaw.length);
        assertArrayEquals(freshRaw, Seal.rawPublic(Seal.publicKey(freshRaw)));
        assertArrayEquals(freshRaw, Seal.publicFromPrivate(Seal.rawPrivate(fresh.getPrivate())));
    }

    @Test
    void roundTrip() {
        KeyPair device = Seal.deviceKeys();
        byte[] pub = Seal.rawPublic(device.getPublic());
        byte[] blob = Seal.seal(pub, utf8(PLAINTEXT));
        assertEquals(32 + PLAINTEXT.length() + 16, blob.length);
        assertArrayEquals(utf8(PLAINTEXT), Seal.open(device.getPrivate(), pub, blob));
    }

    @Test
    void twoSealsOfTheSamePlaintextDiffer() {
        KeyPair device = Seal.deviceKeys();
        byte[] pub = Seal.rawPublic(device.getPublic());
        byte[] a = Seal.seal(pub, utf8(PLAINTEXT));
        byte[] b = Seal.seal(pub, utf8(PLAINTEXT));
        assertFalse(Arrays.equals(a, b));
        assertFalse(Arrays.equals(Arrays.copyOf(a, 32), Arrays.copyOf(b, 32)), "ephemeral key must be fresh");
    }

    @Test
    void tamperedBlobRefused() {
        KeyPair device = Seal.deviceKeys();
        byte[] pub = Seal.rawPublic(device.getPublic());
        byte[] blob = Seal.seal(pub, utf8(PLAINTEXT));
        for (int index : new int[]{0, 31, 32, blob.length - 1}) {
            byte[] bad = blob.clone();
            bad[index] ^= 0x01;
            assertThrows(RelayCryptoException.class, () -> Seal.open(device.getPrivate(), pub, bad), "byte " + index);
        }
        assertThrows(RelayCryptoException.class,
                () -> Seal.open(device.getPrivate(), pub, Arrays.copyOf(blob, blob.length - 1)));
        assertThrows(RelayCryptoException.class, () -> Seal.open(device.getPrivate(), pub, new byte[10]));
        assertThrows(RelayCryptoException.class, () -> Seal.open(device.getPrivate(), pub, new byte[0]));
    }

    @Test
    void otherDeviceCannotOpen() {
        KeyPair device = Seal.deviceKeys();
        KeyPair other = Seal.deviceKeys();
        byte[] pub = Seal.rawPublic(device.getPublic());
        byte[] blob = Seal.seal(pub, utf8(PLAINTEXT));
        assertThrows(RelayCryptoException.class,
                () -> Seal.open(other.getPrivate(), Seal.rawPublic(other.getPublic()), blob));
        assertThrows(RelayCryptoException.class, () -> Seal.open(other.getPrivate(), pub, blob));
    }

    @Test
    void badDevicePublicKeyRefused() {
        assertThrows(IllegalArgumentException.class, () -> Seal.seal(new byte[31], utf8(PLAINTEXT)));
        // the all-zero point has no usable shared secret
        assertThrows(IllegalArgumentException.class, () -> Seal.seal(new byte[32], utf8(PLAINTEXT)));
    }

    @Test
    void commitBindsKeyAndSalt() {
        byte[] pub = HEX.parseHex(BOB_PUBLIC);
        byte[] commit = Seal.commit(pub, SALT);
        assertEquals(32, commit.length);
        assertArrayEquals(commit, Seal.commit(pub.clone(), SALT.clone()));
        assertFalse(Arrays.equals(commit, Seal.commit(HEX.parseHex(ALICE_PUBLIC), SALT)));
        byte[] otherSalt = SALT.clone();
        otherSalt[31] ^= 1;
        assertFalse(Arrays.equals(commit, Seal.commit(pub, otherSalt)));
    }

    @Test
    void checkCodeIsSixDigitsAndDependsOnSaltAndNonce() {
        byte[] pub = HEX.parseHex(BOB_PUBLIC);
        String code = Seal.checkCode(pub, SALT, NONCE);
        assertEquals(6, code.length());
        assertTrue(code.chars().allMatch(Character::isDigit));
        assertEquals(code, Seal.checkCode(pub.clone(), SALT.clone(), NONCE.clone()));
        assertNotEquals(code, Seal.checkCode(HEX.parseHex(ALICE_PUBLIC), SALT, NONCE));
        // a flipped bit repeats the code with chance 1 in a million; these fixed inputs do change it
        byte[] otherSalt = SALT.clone();
        otherSalt[0] ^= 1;
        byte[] otherNonce = NONCE.clone();
        otherNonce[0] ^= 1;
        assertNotEquals(code, Seal.checkCode(pub, otherSalt, NONCE));
        assertNotEquals(code, Seal.checkCode(pub, SALT, otherNonce));
        for (int i = 0; i < 50; i++) {
            byte[] nonce = new byte[32];
            new java.security.SecureRandom().nextBytes(nonce);
            String c = Seal.checkCode(Seal.rawPublic(Seal.deviceKeys().getPublic()), SALT, nonce);
            assertEquals(6, c.length());
            assertTrue(c.chars().allMatch(Character::isDigit));
        }
    }

    @Test
    void commitAndCheckCodeRefuseInputsThatAreNot32Bytes() {
        byte[] pub = HEX.parseHex(BOB_PUBLIC);
        assertThrows(IllegalArgumentException.class, () -> Seal.commit(new byte[31], SALT));
        assertThrows(IllegalArgumentException.class, () -> Seal.commit(pub, new byte[33]));
        assertThrows(IllegalArgumentException.class, () -> Seal.commit(null, SALT));
        assertThrows(IllegalArgumentException.class, () -> Seal.commit(pub, null));
        assertThrows(IllegalArgumentException.class, () -> Seal.checkCode(new byte[31], SALT, NONCE));
        assertThrows(IllegalArgumentException.class, () -> Seal.checkCode(pub, new byte[0], NONCE));
        assertThrows(IllegalArgumentException.class, () -> Seal.checkCode(pub, SALT, new byte[31]));
        assertThrows(IllegalArgumentException.class, () -> Seal.checkCode(pub, SALT, null));
    }

    /**
     * Computed apart from the code under test, on hex strings (ASCII tag, then public key, salt, nonce):
     * {@code echo -n <hex of botmaker-commit-v1 ‖ pub ‖ salt> | xxd -r -p | sha256sum} gives 63e8f1db...; the same with
     * tag botmaker-check-v1 and the nonce appended gives 2c59c35b..., whose first 4 bytes as uint32 big-endian are
     * 744080219; mod 1_000_000 = 80219, zero-padded "080219".
     */
    @Test
    void commitAndCheckCodeMatchTheHandComputation() {
        byte[] pub = HEX.parseHex(BOB_PUBLIC);
        assertEquals(COMMIT, HEX.formatHex(Seal.commit(pub, SALT)));
        assertEquals("080219", Seal.checkCode(pub, SALT, NONCE));
    }

    @Test
    void goldenOpens() throws IOException {
        JsonNode golden = readGolden();
        byte[] devicePublic = HEX.parseHex(golden.get("devicePublic").asText());
        byte[] blob = HEX.parseHex(golden.get("blob").asText());
        String plaintext = golden.get("plaintext").asText();

        assertEquals(BOB_PUBLIC, golden.get("devicePublic").asText());
        assertEquals("hex", golden.get("encoding").asText());
        byte[] opened = Seal.open(Seal.privateKey(HEX.parseHex(golden.get("devicePrivate").asText())), devicePublic, blob);
        assertEquals(plaintext, new String(opened, StandardCharsets.UTF_8));
        byte[] salt = HEX.parseHex(golden.get("salt").asText());
        byte[] nonce = HEX.parseHex(golden.get("nonce").asText());
        assertArrayEquals(SALT, salt);
        assertArrayEquals(NONCE, nonce);
        assertEquals(golden.get("commit").asText(), HEX.formatHex(Seal.commit(devicePublic, salt)));
        assertEquals(COMMIT, golden.get("commit").asText());
        assertEquals(golden.get("checkCode").asText(), Seal.checkCode(devicePublic, salt, nonce));
        assertEquals("080219", golden.get("checkCode").asText());
        assertEquals(golden.get("ephemeralPublic").asText(), HEX.formatHex(Arrays.copyOf(blob, 32)));
        // the same fixed ephemeral key must reproduce the same blob
        assertArrayEquals(blob, Seal.sealWithEphemeral(HEX.parseHex(golden.get("ephemeralPrivate").asText()),
                devicePublic, utf8(plaintext)));
    }

    private static JsonNode readGolden() throws IOException {
        try (InputStream in = SealTest.class.getResourceAsStream(GOLDEN)) {
            if (in == null) throw new IOException("missing test resource " + GOLDEN);
            return JSON.readTree(in);
        }
    }

    /**
     * Writes {@code seal-golden.json} once: {@code mvn -B -q test -Dtest=SealTest#writeGolden -Dseal.writeGolden=true}. Off on
     * normal runs, so the checked-in file never changes by itself.
     */
    @Test
    @EnabledIfSystemProperty(named = "seal.writeGolden", matches = "true")
    void writeGolden() throws IOException {
        byte[] devicePublic = HEX.parseHex(BOB_PUBLIC);
        byte[] ephemeralPrivate = HEX.parseHex(ALICE_PRIVATE);
        byte[] blob = Seal.sealWithEphemeral(ephemeralPrivate, devicePublic, utf8(PLAINTEXT));

        ObjectNode out = JSON.createObjectNode();
        out.put("about", "Golden vector for botmaker-core Seal (task 5). The phone opens blob with devicePrivate and must "
                + "get plaintext and checkCode. All binary values are lowercase hex. Keys are RFC 7748 6.1 test vectors "
                + "(device = Bob, ephemeral = Alice): never use them for anything real.");
        out.put("encoding", "hex");
        out.put("construction", "ephemeral X25519 key e; shared = X25519(e, devicePublic); "
                + "key = HKDF-SHA256(ikm = shared, salt = ephemeralPublic || devicePublic, info = 'botmaker-seal-v1', 32 bytes); "
                + "AES-256-GCM, 12 zero-byte nonce, no AAD; blob = ephemeralPublic (32 bytes) || ciphertext || tag (16 bytes); "
                + "commit = SHA-256(ASCII 'botmaker-commit-v1' || devicePublic || salt); "
                + "checkCode = uint32_be(SHA-256(ASCII 'botmaker-check-v1' || devicePublic || salt || nonce)[0..4]) mod 1000000, "
                + "zero-padded to 6 digits. salt and nonce are 32 bytes each (phone commits to salt, PC sends nonce, phone reveals)");
        out.put("devicePrivate", BOB_PRIVATE);
        out.put("devicePublic", BOB_PUBLIC);
        out.put("ephemeralPrivate", ALICE_PRIVATE);
        out.put("ephemeralPublic", ALICE_PUBLIC);
        out.put("blob", HEX.formatHex(blob));
        out.put("plaintext", PLAINTEXT);
        out.put("salt", HEX.formatHex(SALT));
        out.put("nonce", HEX.formatHex(NONCE));
        out.put("commit", HEX.formatHex(Seal.commit(devicePublic, SALT)));
        out.put("checkCode", Seal.checkCode(devicePublic, SALT, NONCE));

        Path file = Path.of("src/test/resources/seal-golden.json");
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(out) + "\n", StandardCharsets.UTF_8);
    }
}

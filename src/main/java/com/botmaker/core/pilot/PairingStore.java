// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

/**
 * Where the pilot keeps its pairing token and the port it last bound, so a phone that paired once reconnects
 * without scanning again after the core restarts.
 */
public interface PairingStore {

    /** The kept token, or {@code null} when none was minted yet. */
    String token();

    void token(String token);

    /** The port last bound, or {@code 0} when none was. */
    int port();

    void port(int port);

    /** This PC's id at the relay, or {@code null} before it registered. Not secret; survives a token reset. */
    String relayId();

    void relayId(String id);

    /** The secret this PC proves its id with at the relay, or {@code null}. A secret; survives a token reset. */
    String relaySecret();

    void relaySecret(String secret);

    /** The end-to-end key in the pairing link, or {@code null}. A secret; a token reset clears it. */
    String relayKey();

    void relayKey(String key);

    /** The most old relay keys a store keeps. */
    int MAX_OLD_KEYS = 4;

    /**
     * A relay key a re-key replaced, with when ({@code replacedAt}, epoch millis). A secret: {@link #toString} hides
     * the key.
     */
    record OldKey(String key, long replacedAt) {
        @Override
        public String toString() {
            return "OldKey[replacedAt=" + replacedAt + "]";
        }
    }

    /**
     * The last relay keys a re-key replaced, newest first, at most {@link #MAX_OLD_KEYS}: a re-key proves its new
     * pairing under each, so a phone that missed re-keys still takes the newest. Secrets, kept with
     * {@link #relayKey}; survive a token reset and a restart. A copy.
     */
    java.util.List<OldKey> oldRelayKeys();

    /** Keeps {@code keys} (newest first) as {@link #oldRelayKeys}, replacing what was kept. */
    void oldRelayKeys(java.util.List<OldKey> keys);

    /**
     * Whether the relay still has to be told {@code forget-push}: a token reset happened while no relay link was up,
     * so the next one sends it. Cleared once sent.
     */
    boolean relayForgetPush();

    void relayForgetPush(boolean owed);

    /**
     * The account devices this PC trusts, by device id, each with its raw 32-byte X25519 public key: learned only from
     * a join this PC verified and approved, or from a {@code device} message over the encrypted pipe. A re-key seals
     * the new pairing to a device the relay lists only when it is here with the same key, so a relay cannot add its
     * own. Not a secret; survives a token reset and a restart. A copy: changing it changes nothing kept.
     */
    java.util.Map<String, byte[]> trustedDevices();

    /** Keeps {@code devices} as {@link #trustedDevices}, replacing what was kept. */
    void trustedDevices(java.util.Map<String, byte[]> devices);

    /** A store that forgets with the process. */
    static PairingStore inMemory() {
        return new PairingStore() {
            private volatile java.util.Map<String, byte[]> trusted = java.util.Map.of();
            private volatile java.util.List<OldKey> oldKeys = java.util.List.of();

            @Override
            public java.util.List<OldKey> oldRelayKeys() {
                return oldKeys;
            }

            @Override
            public void oldRelayKeys(java.util.List<OldKey> keys) {
                oldKeys = java.util.List.copyOf(keys.subList(0, Math.min(keys.size(), MAX_OLD_KEYS)));
            }

            @Override
            public java.util.Map<String, byte[]> trustedDevices() {
                java.util.Map<String, byte[]> copy = new java.util.LinkedHashMap<>();
                trusted.forEach((id, key) -> copy.put(id, key.clone()));
                return copy;
            }

            @Override
            public void trustedDevices(java.util.Map<String, byte[]> devices) {
                java.util.Map<String, byte[]> copy = new java.util.LinkedHashMap<>();
                devices.forEach((id, key) -> copy.put(id, key.clone()));
                trusted = copy;
            }

            private volatile String token;
            private volatile int port;
            private volatile String relayId;
            private volatile String relaySecret;
            private volatile String relayKey;
            private volatile boolean relayForgetPush;

            @Override
            public boolean relayForgetPush() {
                return relayForgetPush;
            }

            @Override
            public void relayForgetPush(boolean owed) {
                relayForgetPush = owed;
            }

            @Override
            public String relayId() {
                return relayId;
            }

            @Override
            public void relayId(String id) {
                relayId = id;
            }

            @Override
            public String relaySecret() {
                return relaySecret;
            }

            @Override
            public void relaySecret(String secret) {
                relaySecret = secret;
            }

            @Override
            public String relayKey() {
                return relayKey;
            }

            @Override
            public void relayKey(String key) {
                relayKey = key;
            }

            @Override
            public String token() {
                return token;
            }

            @Override
            public void token(String kept) {
                token = kept;
            }

            @Override
            public int port() {
                return port;
            }

            @Override
            public void port(int bound) {
                port = bound;
            }
        };
    }
}

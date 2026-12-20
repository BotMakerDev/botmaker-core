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

    /**
     * Whether the relay still has to be told {@code forget-push}: a token reset happened while no relay link was up,
     * so the next one sends it. Cleared once sent.
     */
    boolean relayForgetPush();

    void relayForgetPush(boolean owed);

    /** A store that forgets with the process. */
    static PairingStore inMemory() {
        return new PairingStore() {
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

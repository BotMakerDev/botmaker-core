// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Core's copy of the relay messages, against the lines of botmaker-relay's {@code relay-messages-golden.json}. */
class RelayMessagesTest {

    @Test
    void writesTheGoldenText() {
        assertEquals("{\"type\":\"paired\",\"v\":1,\"connId\":\"c1a2b3\"}", RelayMessages.paired("c1a2b3"));
        assertEquals("{\"type\":\"refused\",\"v\":1,\"connId\":\"c1a2b3\"}", RelayMessages.refused("c1a2b3"));
        assertEquals("{\"type\":\"forget-push\",\"v\":1}", RelayMessages.forgetPush());
        byte[] salt = new byte[16];
        for (int i = 0; i < 16; i++) salt[i] = (byte) i;
        assertEquals("{\"type\":\"hello\",\"v\":1,\"salt\":\"AAECAwQFBgcICQoLDA0ODw\"}", RelayMessages.hello(salt));
    }

    @Test
    void readsTheGoldenTextAndRefusesTheRejected() {
        assertEquals("incoming", RelayMessages.type("{\"type\":\"incoming\",\"v\":1,\"connId\":\"c1a2b3\"}"));
        assertEquals("c1a2b3", RelayMessages.field("{\"type\":\"incoming\",\"v\":1,\"connId\":\"c1a2b3\"}", "connId"));
        assertEquals("replaced", RelayMessages.type("{\"type\":\"replaced\",\"v\":1}"));
        byte[] salt = RelayMessages.helloSalt("{\"type\":\"hello\",\"v\":1,\"salt\":\"AAECAwQFBgcICQoLDA0ODw\"}");
        assertArrayEquals(new byte[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15}, salt);

        assertEquals("", RelayMessages.type("{\"type\":\"wake\",\"v\":2}"));
        assertEquals("", RelayMessages.type("{\"type\":\"wake\"}"));
        assertEquals("", RelayMessages.type("not json"));
        assertEquals("", RelayMessages.type("[{\"type\":\"wake\",\"v\":1}]"));
        assertNull(RelayMessages.field("{\"type\":\"incoming\",\"v\":1}", "connId"));
        assertNull(RelayMessages.helloSalt("{\"type\":\"hello\",\"v\":1}"));
        assertNull(RelayMessages.helloSalt("{\"type\":\"hello\",\"v\":1,\"salt\":\"AAECAwQFBgcICQoLDA0O\"}"));
        assertNull(RelayMessages.helloSalt("{\"type\":\"hello\",\"v\":1,\"salt\":\"AAECAwQFBgcICQoLDA0ODw==\"}"));
        assertNull(RelayMessages.helloSalt("{\"type\":\"hello\",\"v\":1,\"salt\":\"AAECAwQFBgcICQoLDA0OD+\"}"));
    }
}

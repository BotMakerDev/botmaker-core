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

    /** The account messages the PC sends, field for field as the relay's {@code RelayMessage} records write them. */
    @Test
    void writesTheAccountMessagesAsTheRelayDoes() {
        String id = "abcdefghijklmnopqrstuvwxyz";
        byte[] two = {1, 2};
        assertEquals("{\"type\":\"claim\",\"v\":1,\"idToken\":\"tok\",\"name\":\"Desk\"}", RelayMessages.claim("tok", "Desk"));
        assertEquals("{\"type\":\"release\",\"v\":1}", RelayMessages.release());
        assertEquals("{\"type\":\"join-open\",\"v\":1,\"requestId\":\"" + id + "\",\"nonce\":\"AQI\"}",
                RelayMessages.joinOpen(id, two));
        assertEquals("{\"type\":\"approve\",\"v\":1,\"requestId\":\"" + id + "\",\"sealed\":\"AQI\"}",
                RelayMessages.approve(id, two));
        assertEquals("{\"type\":\"refuse\",\"v\":1,\"requestId\":\"" + id + "\"}", RelayMessages.refuse(id));
        assertEquals("{\"type\":\"device-approved\",\"v\":1,\"deviceId\":\"" + id + "\",\"idToken\":\"tok\"}",
                RelayMessages.deviceApproved(id, "tok"));
        assertEquals("{\"type\":\"rekeyed\",\"v\":1,\"sealed\":[{\"deviceId\":\"" + id + "\",\"blob\":\"AQI\"}]}",
                RelayMessages.rekeyed(java.util.List.of(java.util.Map.entry(id, two))));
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

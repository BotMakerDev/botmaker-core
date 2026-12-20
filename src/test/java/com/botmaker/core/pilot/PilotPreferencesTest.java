// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.transport.TransportKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the pilot keeps between runs: the default way, the saved choice, and the relay identity. */
class PilotPreferencesTest {

    @TempDir
    Path dir;

    @Test
    void freshInstallDefaultsToRelay() {
        assertEquals(TransportKind.RELAY, PilotPreferences.in(dir.resolve(PilotPreferences.NAME)).transport());
        assertEquals(TransportKind.RELAY, PilotPreferences.inMemory().transport());
    }

    @Test
    void anUnrecognisedSavedIdBecomesRelay() throws Exception {
        Path file = dir.resolve(PilotPreferences.NAME);
        Files.writeString(file, "transport=ngrok\n");
        assertEquals(TransportKind.RELAY, PilotPreferences.in(file).transport());
    }

    @Test
    void savedTailnetIsKept() {
        Path file = dir.resolve(PilotPreferences.NAME);
        PilotPreferences.in(file).transport(TransportKind.TAILNET);
        assertEquals(TransportKind.TAILNET, PilotPreferences.in(file).transport());
        for (TransportKind kind : new TransportKind[] {TransportKind.FUNNEL, TransportKind.QUICK_TUNNEL,
                TransportKind.LAN, TransportKind.RELAY}) {
            PilotPreferences.in(file).transport(kind);
            assertEquals(kind, PilotPreferences.in(file).transport());
        }
    }

    @Test
    void theRelayIdentityIsKeptInTheFile() {
        Path file = dir.resolve(PilotPreferences.NAME);
        PilotPreferences first = PilotPreferences.in(file);
        assertNull(first.relayId());
        assertNull(first.relaySecret());
        assertNull(first.relayKey());
        first.relayId("id1");
        first.relaySecret("secret1");
        first.relayKey("key1");

        PilotPreferences later = PilotPreferences.in(file);
        assertEquals("id1", later.relayId());
        assertEquals("secret1", later.relaySecret());
        assertEquals("key1", later.relayKey());
        later.relayKey(null);
        assertNull(PilotPreferences.in(file).relayKey());
    }

    @Test
    void theInMemoryStoreKeepsTheRelayIdentityToo() {
        PairingStore store = PairingStore.inMemory();
        store.relayId("id1");
        store.relaySecret("secret1");
        store.relayKey("key1");
        assertEquals("id1", store.relayId());
        assertEquals("secret1", store.relaySecret());
        assertEquals("key1", store.relayKey());
    }

    @Test
    void tokenResetClearsRelayKeyNotId() {
        PilotPreferences preferences = PilotPreferences.in(dir.resolve(PilotPreferences.NAME));
        preferences.token("old-token");
        preferences.relayId("id1");
        preferences.relaySecret("secret1");
        preferences.relayKey("key1");

        try (Pilot pilot = new Pilot(preferences)) {
            pilot.resetToken();
        }

        assertNull(preferences.token());
        assertNull(preferences.relayKey(), "a reset revokes the end-to-end key with the token");
        assertEquals("id1", preferences.relayId(), "the PC keeps its identity at the relay");
        assertEquals("secret1", preferences.relaySecret());
        assertTrue(PilotPreferences.in(dir.resolve(PilotPreferences.NAME)).relayForgetPush(),
                "a reset while off owes the relay a forget-push, kept across a restart");
        preferences.relayForgetPush(false);
        assertFalse(PilotPreferences.in(dir.resolve(PilotPreferences.NAME)).relayForgetPush());
    }
}

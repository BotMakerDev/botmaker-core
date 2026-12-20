// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.PairingStore;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Core's real relay transport against the real relay (botmaker-relay, its MemoryStore and no push), not
 * {@link FakeRelay}: registration, the control socket, a phone paired through it, sealed frames both ways, and the
 * relay's push answers. The relay is loaded from its own build ({@code target/classes} and the
 * {@code target/runtime-classpath.txt} its Maven build writes) in a class loader of its own, so its Jetty and Jackson
 * never meet core's. Skipped when that build is not there: run {@code mvn -B verify} in botmaker-relay first, or set
 * {@code -Dbotmaker.relay.dir=<path>}.
 */
class RealRelayTest {

    private final List<AutoCloseable> closing = new ArrayList<>();
    private final WebSocketClient phones = new WebSocketClient();
    private Object store;
    private URI base;

    @BeforeEach
    void startRelay() throws Exception {
        Path dir = Path.of(System.getProperty("botmaker.relay.dir", "../botmaker-relay")).toAbsolutePath().normalize();
        Path classes = dir.resolve("target/classes");
        Path classpath = dir.resolve("target/runtime-classpath.txt");
        Assumptions.assumeTrue(Files.isDirectory(classes.resolve("com/botmaker/relay")) && Files.isRegularFile(classpath),
                "botmaker-relay is not built at " + dir);

        URLClassLoader loader = new URLClassLoader(urls(classes, classpath), ClassLoader.getPlatformClassLoader());
        closing.add(loader);
        Class<?> config = loader.loadClass("com.botmaker.relay.RelayConfig");
        Class<?> storeType = loader.loadClass("com.botmaker.relay.store.Store");
        Object relayConfig = config.getConstructor(int.class, String.class, String.class, Path.class, Path.class,
                int.class, String.class).newInstance(0, "unused", "unused", Path.of("/unused"), null, 150, "127.0.0.1");
        store = loader.loadClass("com.botmaker.relay.store.MemoryStore").getConstructor(Clock.class)
                .newInstance(Clock.systemUTC());
        Class<?> serverType = loader.loadClass("com.botmaker.relay.RelayServer");
        Object server = serverType.getConstructor(config, storeType).newInstance(relayConfig, store);
        closing.add((AutoCloseable) server);
        serverType.getMethod("start").invoke(server);
        int port = (int) serverType.getMethod("port").invoke(server);
        base = URI.create("http://127.0.0.1:" + port);
        phones.start();
        closing.add(phones::stop);
    }

    @AfterEach
    void stop() throws Exception {
        for (AutoCloseable each : closing.reversed()) each.close();
    }

    private static URL[] urls(Path classes, Path classpath) throws IOException {
        List<URL> urls = new ArrayList<>();
        urls.add(classes.toUri().toURL());
        for (String entry : Files.readString(classpath).trim().split(java.io.File.pathSeparator)) {
            if (!entry.isBlank()) urls.add(Path.of(entry).toUri().toURL());
        }
        return urls.toArray(URL[]::new);
    }

    @SuppressWarnings("unchecked")
    private List<String> pushTargets(String pcId) throws Exception {
        return (List<String>) store.getClass().getMethod("pushTargets", String.class).invoke(store, pcId);
    }

    @Test
    void aPhonePairsThroughTheRealRelayAndTheProtocolHolds() throws Exception {
        PairingStore pairing = PairingStore.inMemory();
        try (EchoPilot local = new EchoPilot()) {
            RelayClient client = new RelayClient(base, pairing, RelayClient.Timing.DEFAULT);
            closing.add(client::close);
            String pcId = client.open(local.port());
            assertNotNull(pcId, "registered with the real relay");

            TestPhone phone = TestPhone.connect(phones, base, pcId, Base64.getUrlDecoder().decode(client.key()));
            phone.sendToken("any");
            String paired = phone.relayTexts.poll(10, TimeUnit.SECONDS);
            assertNotNull(paired, "the relay forwarded the PC's paired");
            assertTrue(paired.contains("\"type\":\"paired\""), paired);
            assertNotNull(phone.nextText("runs"), "the local server's first message reached the phone, sealed");

            phone.sendText("{\"type\":\"echo\",\"n\":1}");
            assertNotNull(phone.nextText("echo"), "and the phone's frame reached the local server and back");

            phone.sendRelayText("{\"type\":\"register-push\",\"v\":1,\"token\":\"fcm-test\"}");
            assertEquals("{\"type\":\"push-ack\",\"v\":1,\"of\":\"register-push\"}",
                    phone.relayTexts.poll(10, TimeUnit.SECONDS), "the relay stored it and said so");
            assertEquals(List.of("fcm-test"), pushTargets(pcId));

            client.tokenReset();                    // forget-push, answered push-ack (which core reads and ignores)
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!pushTargets(pcId).isEmpty() && System.nanoTime() < end) Thread.sleep(20);
            assertEquals(List.of(), pushTargets(pcId), "the relay forgot the PC's push targets");
            assertFalse(pairing.relayForgetPush(), "nothing owed");
            assertTrue(phone.closed.get(10, TimeUnit.SECONDS).startsWith("1008"), "a token reset refuses the phone");
        }
    }
}

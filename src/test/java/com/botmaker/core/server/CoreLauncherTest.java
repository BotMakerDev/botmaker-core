// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreLauncherTest {

    @TempDir
    Path dir;

    private final List<CoreMain.Running> cores = new CopyOnWriteArrayList<>();
    private final List<CoreServer> servers = new CopyOnWriteArrayList<>();

    @AfterEach
    void stopCores() {
        cores.forEach(CoreMain.Running::close);
        servers.forEach(CoreServer::close);
    }

    @Test
    void twoStartersOneCore() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(2);
        CoreLauncher.Starter starter = d -> {
            starts.incrementAndGet();
            start(d, "1.0");
        };
        ExecutorService two = Executors.newFixedThreadPool(2);
        try {
            List<Future<CoreLauncher.Address>> found = two.invokeAll(List.of(
                    () -> { ready.countDown(); ready.await(); return CoreLauncher.connect(dir, "1.0", starter); },
                    () -> { ready.countDown(); ready.await(); return CoreLauncher.connect(dir, "1.0", starter); }));
            assertEquals(1, starts.get());
            assertEquals(found.get(0).get().port(), found.get(1).get().port());
        } finally {
            two.shutdownNow();
        }
    }

    @Test
    void anOlderCoreWithNoClientQuitsForTheNewOne() throws Exception {
        CountDownLatch oldEnded = new CountDownLatch(1);
        CoreMain.Running old = CoreMain.serve(dir, "1.0", CoreServer.Idle.DEFAULT, oldEnded::countDown);
        CoreLauncher.Address at = CoreLauncher.connect(dir, "2.0", d -> start(d, "2.0"));
        assertTrue(oldEnded.await(5, TimeUnit.SECONDS));
        assertNotEquals(old.server().port(), at.port());
        assertEquals("2.0", CoreLauncher.info(at).orElseThrow().version());
    }

    @Test
    void anOlderCoreInUseRefusesTheNewClientNamingBoth() throws Exception {
        CoreMain.Running old = start(dir, "1.0");
        CoreLauncher.Address at = CoreLauncher.connect(dir, "1.0", d -> { throw new AssertionError("started"); });
        try (ChannelClient attached = ChannelClient.open(at, "1.0", m -> { }, () -> { })) {
            CoreLauncher.Refused refused = assertThrows(CoreLauncher.Refused.class,
                    () -> CoreLauncher.connect(dir, "2.0", d -> { throw new AssertionError("started"); }));
            assertTrue(refused.getMessage().contains("1.0") && refused.getMessage().contains("2.0"),
                    refused.getMessage());
            assertTrue(CoreLauncher.info(at).isPresent(), "the old core keeps running");
        }
        assertEquals(old.server().port(), at.port());
    }

    @Test
    void aKilledCoresFileIsPassedOver() throws Exception {
        new CoreFile("1.0", 999_999, freePort()).write(dir);
        AtomicInteger starts = new AtomicInteger();
        CoreLauncher.Address at = CoreLauncher.connect(dir, "1.0", d -> {
            starts.incrementAndGet();
            start(d, "1.0");
        });
        assertEquals(1, starts.get());
        assertEquals("1.0", CoreLauncher.info(at).orElseThrow().version());
    }

    @Test
    void aCoreThatDiesAsItStartsFailsAtOnce() {
        CoreLauncher.Starter dies = new CoreLauncher.Starter() {
            @Override
            public void start(Path d) {
            }

            @Override
            public boolean ended() {
                return true;
            }
        };
        long before = System.nanoTime();
        IOException failed = assertThrows(IOException.class, () -> CoreLauncher.connect(dir, "1.0", dies));
        assertTrue(failed.getMessage().contains("core.log"), failed.getMessage());
        assertTrue(System.nanoTime() - before < TimeUnit.SECONDS.toNanos(5), "no wait for a dead core");
    }

    @Test
    void aCoreEndingSlowlyIsWaitedOutAndTheNextTakesItsPort() throws Exception {
        int port = freePort();
        String token = CoreLauncher.token(dir);
        CoreFile file = new CoreFile("1.0", ProcessHandle.current().pid(), port);
        AtomicReference<CoreServer> old = new AtomicReference<>();
        old.set(CoreServer.start(port, token, "1.0", new CoreServer.Hooks(CoreServer.Idle.DEFAULT, () -> false,
                channel -> { }, () -> {
                    try {
                        Thread.sleep(1500);   // a project closing, a run's files written: the port still held
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    old.get().close();
                    file.removeFrom(dir);
                })));
        servers.add(old.get());
        file.write(dir);
        CoreLauncher.Address at = new CoreLauncher.Address(port, token);
        old.get().quit(false, null);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!CoreLauncher.info(at).map(CoreServer.Info::ending).orElse(false) && System.nanoTime() < until) {
            Thread.sleep(20);
        }
        assertTrue(CoreLauncher.info(at).orElseThrow().ending(), "the old core is ending");

        CoreLauncher.Address next = CoreLauncher.connect(dir, "1.0", d -> {
            try {
                cores.add(CoreMain.serve(d, port, "1.0", CoreServer.Idle.DEFAULT, OpenProject.Libraries.MAVEN,
                        () -> { }));
            } catch (Exception e) {
                throw new IOException("the next core found the port taken: " + e.getMessage(), e);
            }
        });
        assertEquals(port, next.port());
        assertTrue(CoreLauncher.info(next).filter(core -> !core.ending()).isPresent());
    }

    @Test
    void aReleasedClientUsesTheCheckoutsCore() throws Exception {
        CoreMain.Running checkout = start(dir, "1.1-SNAPSHOT");
        CoreLauncher.Address at = CoreLauncher.connect(dir, "1.0", d -> { throw new AssertionError("started"); });
        assertEquals(checkout.server().port(), at.port());
        assertEquals("1.1-SNAPSHOT", CoreLauncher.info(at).orElseThrow().version());
        try (ChannelClient attached = ChannelClient.open(at, "1.0", m -> { }, () -> { })) {
            assertEquals(1, checkout.server().clients(), "the released client attaches");
        }
    }

    @Test
    void aCheckoutsClientStillQuitsAReleasedCoreNobodyUses() {
        assertFalse(CoreLauncher.winsOver("1.0", "1.1-SNAPSHOT"));
        assertFalse(CoreLauncher.winsOver("1.0-SNAPSHOT", "1.1-SNAPSHOT"));
        assertTrue(CoreLauncher.winsOver("1.1-SNAPSHOT", "1.0"));
    }

    @Test
    void theHolderOfThePortIsTheCoreItsFileNamesThere() throws Exception {
        int other = freePort();
        assertTrue(CoreMain.holder(dir, other).isEmpty(), "no file");
        CoreMain.Running core = start(dir, "1.0");
        int port = core.server().port();
        assertTrue(CoreMain.holder(dir, port).orElseThrow().contains("1.0"), CoreMain.holder(dir, port).toString());
        assertTrue(CoreMain.holder(dir, other).isEmpty(), "another port");
        new CoreFile("1.0", core.file().pid(), other).write(dir);
        assertTrue(CoreMain.holder(dir, other).isEmpty(), "a killed core's file, its port held by something else");
    }

    @Test
    void aReleasedCommandNeverReplacesACheckoutsOne() throws Exception {
        Path classes = Files.createDirectories(dir.resolve("checkout/target/classes"));
        List<String> checkout = List.of("java", "-cp", classes.toString(), "Main");
        List<String> released = List.of("java", "-cp", dir.resolve("botmaker-core-0.4.0.jar").toString(), "Main");
        Path saved = dir.resolve(CoreLauncher.COMMAND_FILE);

        CoreLauncher.remember(dir, released);
        assertTrue(Files.readString(saved).contains("0.4.0"), "a released command is saved when none is");
        CoreLauncher.remember(dir, checkout);
        assertTrue(Files.readString(saved).contains("target"), "a checkout's replaces a released one");
        CoreLauncher.remember(dir, released);
        assertTrue(Files.readString(saved).contains("target"), "a released one never replaces it, a Studio of "
                + "another install would otherwise start the bridge's core on old jars");

        Files.delete(classes);
        CoreLauncher.remember(dir, released);
        assertTrue(Files.readString(saved).contains("0.4.0"), "replaced once its checkout is gone");
    }

    private CoreMain.Running start(Path d, String version) {
        try {
            CoreMain.Running core = CoreMain.serve(d, version, CoreServer.Idle.DEFAULT, () -> { });
            cores.add(core);
            return core;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}

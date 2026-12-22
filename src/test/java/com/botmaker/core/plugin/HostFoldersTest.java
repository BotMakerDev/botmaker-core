// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.project.ProjectPreferences;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.api.source.PluginValues;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The newest version of a plugin bound on this PC serves its values of this PC alone. */
class HostFoldersTest {

    private static final List<String> CLASSPATH =
            Arrays.asList(System.getProperty("java.class.path").split(File.pathSeparator));

    @TempDir
    Path root;

    @BeforeEach
    void at() {
        HostFolders.rootAt(root);
    }

    @AfterEach
    void back() {
        HostFolders.rootAt(null);
    }

    /** The test plugin at {@code version}, its jar in the repository layout so its version is read off the path. */
    private static LoadedPlugin at(String version) {
        StudioPlugin plugin = TestPlugins.plugin(StudioPlugin.declare().values(TestPlugins.holder(
                () -> List.of(HostValuesTest.GREETING))));
        Path jar = Path.of("repo", "com", "example", "pc", version, "pc-" + version + ".jar").toAbsolutePath();
        return new LoadedPlugin(TestPlugins.coordinate("pc"), "pc", jar, plugin);
    }

    @Test
    void aHomeBindServesWithNoProject() {
        LoadedPlugin home = at("2.0.0");
        HostFolders.bound(List.of(home), CLASSPATH);

        PluginValues values = HostFolders.of(home);
        assertEquals(Optional.empty(), values.create(HostValuesTest.GREETING));
        assertTrue(values.ids().contains(HostValuesTest.GREETING.id()), values.ids().toString());
        assertEquals("2.0.0", ((HostValues) values).recorded());
    }

    @Test
    void aProjectsOlderVersionGetsTheNewestCopy() {
        LoadedPlugin newest = at("2.0.0");
        HostFolders.bound(List.of(newest), CLASSPATH);
        PluginValues served = HostFolders.of(newest);

        LoadedPlugin older = at("1.4.0");
        HostFolders.bound(List.of(older), CLASSPATH);
        assertSame(served, HostFolders.of(older), "the older version reads and writes through the newest's copy");
        assertEquals("2.0.0", HostFolders.servingVersion(older.coordinate()));

        HostFolders.bound(List.of(at("2.1.0")), CLASSPATH);
        assertEquals("2.1.0", HostFolders.servingVersion(older.coordinate()), "a newer bind takes over");
    }

    /**
     * A {@code -SNAPSHOT} built again under the same version, with one value more (2026-11-25: a reload kept serving
     * the old build, so {@code Runs.java} never gained the value and every run's write of it was refused).
     */
    @Test
    void aRebuiltJarOfTheSameVersionServesAndAddsItsNewValue() throws Exception {
        Path jar = Files.createDirectories(root.resolve("repo/com/example/pc/2.0.0-SNAPSHOT"))
                .resolve("pc-2.0.0-SNAPSHOT.jar");
        Files.writeString(jar, "first build");
        Files.setLastModifiedTime(jar, FileTime.fromMillis(1_000_000));
        LoadedPlugin first = built(jar, HostValuesTest.GREETING);
        HostFolders.bound(List.of(first), CLASSPATH);
        assertEquals(List.of(), HostFolders.readyForRun());
        HostValues served = (HostValues) HostFolders.of(first);
        assertTrue(served.open(HostValuesTest.SPEED).isEmpty(), "not declared yet");

        HostFolders.bound(List.of(built(jar, HostValuesTest.GREETING)), CLASSPATH);
        assertSame(served, HostFolders.of(first), "the same build bound again keeps the copy serving");

        Files.setLastModifiedTime(jar, FileTime.fromMillis(2_000_000));
        LoadedPlugin rebuilt = built(jar, HostValuesTest.GREETING, HostValuesTest.SPEED);
        HostFolders.bound(List.of(rebuilt), CLASSPATH);
        assertEquals(List.of(), HostFolders.readyForRun());

        HostValues now = (HostValues) HostFolders.of(rebuilt);
        assertEquals(3, now.open(HostValuesTest.SPEED).orElseThrow().value(Integer.class).orElseThrow());
        assertTrue(now.open(HostValuesTest.GREETING).isPresent(), "what was there stays");
    }

    private static LoadedPlugin built(Path jar, ManagedValue<?>... values) {
        StudioPlugin plugin = TestPlugins.plugin(StudioPlugin.declare().values(TestPlugins.holder(
                () -> List.of(values))));
        return new LoadedPlugin(TestPlugins.coordinate("pc"), "pc", jar, plugin);
    }

    /**
     * Two open bots each bind the plugin in a loader of their own (2026-12-09: binding GoogleSignIn left SwordXStaff's
     * SDK reading the account book as GoogleSignIn's classes, so {@code value(HostKnown.class)} was empty): a read asked
     * by a set that binds the serving build uses that set's grammar, any other the latest bind's.
     */
    @Test
    void aReadUsesTheAskingSetsGrammarWhenItBindsTheServingBuild() {
        LoadedPlugin plugin = at("2.0.0");
        PluginCoordinate folder = HostFolders.canonical(plugin.coordinate());
        ValueGrammar asker = ValueGrammar.of(List.of(), List.of());
        ValueGrammar latest = ValueGrammar.of(List.of(), List.of());

        assertSame(asker, HostFolders.asking(folder, "2.0.0", 0, List.of(plugin), asker, () -> latest));
        assertSame(latest, HostFolders.asking(folder, "2.0.0", 0, List.of(), asker, () -> latest), "a set without it");
        assertSame(latest, HostFolders.asking(folder, "2.0.0", 0, List.of(plugin), null, () -> latest), "no grammar");
        assertSame(latest, HostFolders.asking(folder, "2.0.0", 0, List.of(at("1.4.0")), asker, () -> latest),
                "an older version reads the serving shape with the serving build's grammar");
        assertSame(latest, HostFolders.asking(folder, "2.0.0", 7, List.of(plugin), asker, () -> latest),
                "another build of the version");
    }

    /**
     * The home plugins on a newer SDK serve the account book to a bot on an older one (2026-12-22: GoogleSignIn was
     * dealt no account, the book read as the newer SDK's classes): a value is opened with the asker's own grammar,
     * whatever version it binds, while the folder is repaired by the serving one's ({@link HostFolders#asking}).
     */
    @Test
    void aValueOpensWithTheAskersGrammarAtAnyVersion() {
        PluginCoordinate folder = HostFolders.canonical(at("2.0.0").coordinate());
        ValueGrammar asker = ValueGrammar.of(List.of(), List.of());
        ValueGrammar latest = ValueGrammar.of(List.of(), List.of());

        assertSame(asker, HostFolders.opening(folder, List.of(at("1.4.0")), asker, () -> latest), "an older version");
        assertSame(asker, HostFolders.opening(folder, List.of(at("2.0.0")), asker, () -> latest));
        assertSame(latest, HostFolders.opening(folder, List.of(), asker, () -> latest), "a set without it");
        assertSame(latest, HostFolders.opening(folder, List.of(at("1.4.0")), null, () -> latest), "no grammar");
    }

    @Test
    void anOpenedValueIsReadByTheOpenersGrammar() {
        AtomicInteger opens = new AtomicInteger();
        ValueGrammar serving = ValueGrammar.of(List.of(), List.of());
        HostValues values = new HostValues(root, TestPlugins.coordinate("pc"), "2.0.0",
                List.of(HostValuesTest.GREETING), () -> serving, () -> {
                    opens.incrementAndGet();
                    return serving;
                }, HomeServices.BARE, () -> CLASSPATH.stream().map(Path::of).toList());

        assertEquals(Optional.empty(), values.create(HostValuesTest.GREETING));
        assertEquals(0, opens.get(), "a holder is made by the serving version's grammar");
        assertTrue(values.open(HostValuesTest.GREETING).isPresent());
        assertEquals(1, opens.get());
    }

    @Test
    void aNewerVersionKeepingNothingEndsTheOlderCopy() {
        HostFolders.bound(List.of(at("2.0.0")), CLASSPATH);
        StudioPlugin none = TestPlugins.plugin(StudioPlugin.declare());
        Path jar = Path.of("repo", "com", "example", "pc", "3.0.0", "pc-3.0.0.jar").toAbsolutePath();
        LoadedPlugin newer = new LoadedPlugin(TestPlugins.coordinate("pc"), "pc", jar, none);
        HostFolders.bound(List.of(newer), CLASSPATH);
        assertSame(PluginValues.NONE, HostFolders.of(newer));
    }

    @Test
    void botMakersTwoGroupIdsKeepOneFolder() {
        PluginCoordinate old = new PluginCoordinate("com.github.LiQiyeDev", "sdk");
        PluginCoordinate now = new PluginCoordinate("com.github.BotMakerDev", "sdk");
        assertEquals(HostFolders.canonical(now), HostFolders.canonical(old));
        assertEquals(new PluginCoordinate("com.example", "pc"), HostFolders.canonical(TestPlugins.coordinate("pc")));
    }

    @Test
    void aPluginWithNoValuesOfThisPcIsServedNone() {
        StudioPlugin plain = TestPlugins.plugin(StudioPlugin.declare());
        LoadedPlugin loaded = TestPlugins.loaded("plain", plain);
        HostFolders.bound(List.of(loaded), CLASSPATH);
        assertSame(PluginValues.NONE, HostFolders.of(loaded));
    }

    @Test
    void aPluginsFolderIsNoProjectToOpenNorARecent() throws Exception {
        Path folder = root.resolve("plugins").resolve("com_example").resolve("pc");
        Files.createDirectories(folder.resolve("src/main/java"));
        Files.writeString(folder.resolve("pom.xml"), "<project/>");

        assertTrue(HostFolders.ownedByAPlugin(folder).orElseThrow().contains("plugin's own windows"));
        assertTrue(HostFolders.ownedByAPlugin(folder.resolve("..").resolve("pc")).isPresent());
        assertTrue(HostFolders.ownedByAPlugin(root.resolve("bots").resolve("mine")).isEmpty());

        ProjectPreferences prefs = new ProjectPreferences();
        prefs.recordOpened(folder);
        assertTrue(prefs.getRecentProjects().isEmpty());
        assertNull(prefs.lastOpenedDirectory());
    }
}

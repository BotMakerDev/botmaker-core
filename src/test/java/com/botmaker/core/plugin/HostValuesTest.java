// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.project.vcs.ProjectVcs;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.plugin.api.managed.HostHolder;
import com.botmaker.plugin.api.managed.ManagedId;
import com.botmaker.plugin.api.managed.ManagedMarker;
import com.botmaker.plugin.api.slot.ValueContext;
import com.botmaker.plugin.api.source.ManagedMethod;
import com.botmaker.plugin.api.source.ManagedOpenSet;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.api.value.ComponentType;
import com.botmaker.plugin.host.PluginCoordinate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A plugin's values of this PC, kept as Java in its host folder. */
public class HostValuesTest {

    @ManagedMarker
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    public @interface PcValue {

        Id value();

        enum Id implements ManagedId<Holder> { GREETING, SPEED, NAMES, SPOT }

        enum Holder implements HostHolder { EMULATORS, NAMES }
    }

    @ManagedMarker
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    public @interface BotValue {

        Id value();

        enum Id implements ManagedId<Holder> { SETTINGS }

        enum Holder { SDK }
    }

    public static final ManagedMethod<String> GREETING = ManagedValue.method(PcValue.Id.GREETING)
            .in(PcValue.Holder.EMULATORS).holds(String.class, "hello").because("This PC's greeting.");
    static final ManagedMethod<Integer> SPEED = ManagedValue.method(PcValue.Id.SPEED)
            .in(PcValue.Holder.EMULATORS).holds(Integer.class, 3).because("This PC's speed.");
    static final ManagedOpenSet.OfConstants<String> NAMES = ManagedValue.openSet(PcValue.Id.NAMES)
            .of(String.class).in(PcValue.Holder.NAMES).because("This PC's names.");
    static final ManagedMethod<String> SETTINGS = ManagedValue.method(BotValue.Id.SETTINGS)
            .in(BotValue.Holder.SDK).holds(String.class, "").because("The bot's.");

    static final PluginCoordinate PLUGIN = new PluginCoordinate("com.github.Example", "my-plugin");

    @TempDir
    Path root;

    private HostValues values(String version) {
        List<Path> classpath = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .map(Path::of).toList();
        return new HostValues(root, PLUGIN, version, List.of(GREETING, SPEED, NAMES, SETTINGS),
                ValueGrammar.empty(), null, () -> classpath);
    }

    private static String text(Path file) throws Exception {
        return Files.readString(file);
    }

    @Test
    void createThenOpenThenWriteRoundTrips() throws Exception {
        HostValues values = values("1.0.0");
        assertEquals(List.of(), values.ids());
        assertTrue(values.open(GREETING).isEmpty());

        assertEquals(Optional.empty(), values.create(GREETING));
        Path file = values.sourcesDir().resolve("Emulators.java");
        assertTrue(Files.isRegularFile(file), "the holder is written");
        assertTrue(text(file).startsWith("package com_github_example.my_plugin;"), text(file));
        assertEquals(root.resolve("plugins/com_github_example/my_plugin"), values.folder());
        assertEquals(values.folder().resolve("src/main/java/com_github_example/my_plugin"), values.sourcesDir());
        assertTrue(values.ids().contains(GREETING.id()), values.ids().toString());
        assertEquals("1.0.0", values.recorded());

        ValueContext opened = values.open(GREETING).orElseThrow();
        opened.set("goodbye");
        assertTrue(text(file).contains("\"goodbye\""), text(file));
        assertEquals(List.of("Set GREETING", "Added GREETING", "Initial commit"), titles(values),
                "each accepted write is one commit, newest first");
        assertTrue(vcs(values).status().isClean(), "nothing a write made is left out of its commit");
    }

    @Test
    void aProcessThatMayNotWriteReadsAndWritesNothing() throws Exception {
        HostValues values = values("1.0.0");
        Path file = values.sourcesDir().resolve("Emulators.java");
        HostValues.refuseWrites("Changed on the PC only.");
        try {
            assertEquals(Optional.of("Changed on the PC only."), values.create(GREETING));
            assertFalse(Files.exists(file));
        } finally {
            HostValues.refuseWrites(null);
        }
        assertEquals(Optional.empty(), values.create(GREETING));
        String before = text(file);
        List<String> commits = titles(values);

        HostValues.refuseWrites("Changed on the PC only.");
        try {
            ValueContext opened = values.open(GREETING).orElseThrow();
            assertEquals(Optional.of("hello"), opened.value(String.class));
            opened.set("goodbye");
            assertEquals(before, text(file));
            assertEquals(commits, titles(values));
        } finally {
            HostValues.refuseWrites(null);
        }
        values.open(GREETING).orElseThrow().set("goodbye");
        assertTrue(text(file).contains("\"goodbye\""), text(file));
    }

    @Test
    void aRunsWritesAreOneCommitAfterIt() throws Exception {
        HostValues values = values("1.0.0");

        assertEquals(Optional.empty(), values.readyForRun());
        assertTrue(values.open(GREETING).isPresent() && values.open(SPEED).isPresent(), "every method value is made");
        assertTrue(values.open(SETTINGS).isEmpty(), "the bot's is not this PC's");
        List<String> before = titles(values);

        Path file = values.sourcesDir().resolve("Emulators.java");
        Files.writeString(file, text(file).replace("\"hello\"", "\"from a run\""));
        assertEquals(Optional.empty(), values.commitRun("Run of Farm"));
        assertEquals(Optional.empty(), values.commitRun("Run of Farm"));

        List<String> after = titles(values);
        assertEquals(before.size() + 1, after.size(), "one commit, and none for a run that wrote nothing: " + after);
        assertEquals("Run of Farm", after.getFirst());
        assertEquals("from a run", values.open(GREETING).orElseThrow().value(String.class).orElseThrow());
    }

    private static ProjectVcs vcs(HostValues values) {
        return new ProjectVcs(values.folder());
    }

    private static List<String> titles(HostValues values) throws Exception {
        return vcs(values).history().stream().map(ProjectVcs.CommitInfo::title).toList();
    }

    @Test
    void aMissingMethodIsAddedToItsHolder() throws Exception {
        HostValues values = values("1.0.0");
        values.create(GREETING);
        Path file = values.sourcesDir().resolve("Emulators.java");
        if (values.ids().contains(SPEED.id())) {
            // The holder was written with every value it holds; drop one to see it come back.
            Files.writeString(file, text(file).replaceAll("(?s)\\s*@[\\w.]*PcValue\\([\\w.]*SPEED\\).*?}\\s*", "\n"));
        }
        assertEquals(Optional.empty(), values.create(SPEED));
        assertTrue(values.ids().contains(SPEED.id()), values.ids().toString());
    }

    @Test
    void wrongHolderRefused() {
        HostValues values = values("1.0.0");
        Optional<String> refused = values.create(SETTINGS);
        assertTrue(refused.orElseThrow().contains("bot's value"), refused.get());
        assertTrue(values.open(SETTINGS).isEmpty());
        assertFalse(Files.exists(values.folder()), "nothing is written");

        assertTrue(HostValues.notTheBots(GREETING).contains("hostValues()"));
    }

    @Test
    void anOpenSetIsRefusedWithWords() {
        Optional<String> refused = values("1.0.0").create(NAMES);
        assertTrue(refused.orElseThrow().contains("method values only"), refused.get());
    }

    @Test
    void uncompilableRefused() throws Exception {
        HostValues values = values("1.0.0");
        values.create(GREETING);
        Path file = values.sourcesDir().resolve("Emulators.java");
        String before = text(file);
        // A helper class beside it that breaks once the folder is compiled with the next write.
        Files.writeString(values.sourcesDir().resolve("Broken.java"),
                "package com_github_example.my_plugin; class Broken { int x = \"no\"; }");

        List<String> history = titles(values);

        ValueContext opened = values.open(GREETING).orElseThrow();
        opened.set("again");
        assertEquals(before, text(file), "the file is put back");
        assertEquals(history, titles(values), "a refused write commits nothing");
    }

    @Test
    void olderVersionRefused() throws Exception {
        values("2.0.0").create(GREETING);
        HostValues older = values("1.9.9");
        Path file = older.sourcesDir().resolve("Emulators.java");
        String before = text(file);

        older.open(GREETING).orElseThrow().set("older");
        assertEquals(before, text(file));
        Files.delete(file);
        Optional<String> refused = older.create(GREETING);
        assertTrue(refused.orElseThrow().contains("newer"), refused.toString());
        assertFalse(Files.exists(file));
        assertEquals("2.0.0", older.recorded());
        assertTrue(values("2.0.0-SNAPSHOT").create(GREETING).isPresent(), "a dev build never writes over its release");

        values("2.0.0").create(GREETING);

        values("2.1.0-SNAPSHOT").open(GREETING).orElseThrow().set("newer");
        assertEquals("2.1.0-SNAPSHOT", older.recorded());
    }

    @Test
    void aDeletedHolderOpensEmptyAndIsWrittenAgain() throws Exception {
        HostValues values = values("1.0.0");
        values.create(GREETING);
        Files.delete(values.sourcesDir().resolve("Emulators.java"));

        assertTrue(values.open(GREETING).isEmpty());
        assertEquals(Optional.empty(), values.create(GREETING));
        assertTrue(values.open(GREETING).isPresent());
    }

    /** A read parses a class again only when its text changed: a write by another copy is still seen at once. */
    @Test
    void aReadSeesAnotherCopysWriteAfterAnEarlierRead() {
        HostValues first = values("1.0.0");
        first.create(GREETING);
        first.open(GREETING).orElseThrow().set("mine");
        assertEquals(Optional.of("mine"), first.open(GREETING).orElseThrow().value(String.class));

        values("1.0.0").open(GREETING).orElseThrow().set("theirs");
        assertEquals(Optional.of("theirs"), first.open(GREETING).orElseThrow().value(String.class));
    }

    @Test
    void twoWritersCommitEachWriteInTurn() throws Exception {
        HostValues first = values("1.0.0");
        first.create(GREETING);
        first.create(SPEED);
        HostValues second = values("1.0.0");
        int writes = 4;
        Thread greeting = Thread.ofPlatform().start(() -> {
            for (int i = 0; i < writes; i++) first.open(GREETING).orElseThrow().set("g" + i);
        });
        Thread speed = Thread.ofPlatform().start(() -> {
            for (int i = 0; i < writes; i++) second.open(SPEED).orElseThrow().set(10 + i);
        });
        greeting.join();
        speed.join();

        List<String> titles = titles(first);
        assertEquals(writes, titles.stream().filter("Set GREETING"::equals).count(), titles.toString());
        assertEquals(writes, titles.stream().filter("Set SPEED"::equals).count(), titles.toString());
        assertTrue(vcs(first).status().isClean(), "no write is left uncommitted");
        String last = text(first.sourcesDir().resolve("Emulators.java"));
        assertTrue(last.contains("\"g3\"") && last.contains("return 13;"), last);
    }

    /** A record only a plugin's grammar reads, as the SDK's account book ({@code HostKnown}) is. */
    public record Spot(String name, int at) {}

    static final ManagedMethod<Spot> SPOT = ManagedValue.method(PcValue.Id.SPOT)
            .in(PcValue.Holder.EMULATORS).holds(Spot.class, new Spot("home", 1)).because("This PC's spot.");

    /**
     * The copy serving this PC's values reads with the grammar bound now, not the one of the bind that made it
     * (2026-11-28): a rebind loads the plugin's classes anew, and a value read with the first bind's grammar was an
     * object of the old classes, which the asker's class refused, so the SDK's account book "could not be read".
     */
    @Test
    void aValueIsReadWithTheGrammarBoundNow() {
        ValueGrammar knows = ValueGrammar.of(List.of(), List.of(ComponentType.part(Spot.class).writtenAsRecord()));
        AtomicReference<ValueGrammar> bound = new AtomicReference<>(knows);
        HostValues values = new HostValues(root, PLUGIN, "1.0.0", List.of(SPOT), bound::get, null, List::of);
        assertEquals(Optional.empty(), values.create(SPOT));
        assertEquals(Optional.of(new Spot("home", 1)), values.open(SPOT).orElseThrow().value(Spot.class));

        bound.set(ValueGrammar.empty());
        assertEquals(Optional.empty(), values.open(SPOT).flatMap(opened -> opened.value(Spot.class)),
                "a grammar that no longer knows the record reads nothing");
        bound.set(knows);
        assertEquals(Optional.of(new Spot("home", 1)), values.open(SPOT).orElseThrow().value(Spot.class),
                "the grammar bound again reads it, the file's earlier parse not kept");
    }

    /**
     * The copy serving the folder and the bot asking each loaded the plugin in a loader of their own (2026-12-22,
     * GoogleSignIn on an older SDK than the home plugins): the value's type is the asker's class too, not only the
     * grammar, or the account book reads as nothing and the bot is dealt no account.
     */
    @Test
    void aValueOpensAsTheClassOfTheAskersLoader() throws Exception {
        try (SpotLoader loader = new SpotLoader()) {
            Class<?> askers = loader.loadClass(Spot.class.getName());
            assertNotSame(Spot.class, askers);
            ValueGrammar serving = ValueGrammar.of(List.of(),
                    List.of(ComponentType.part(Spot.class).writtenAsRecord()));
            ValueGrammar asker = ValueGrammar.of(List.of(), List.of(ComponentType.part(askers).writtenAsRecord()));
            HostValues values = new HostValues(root, PLUGIN, "2.0.0", List.of(SPOT), () -> serving, () -> asker,
                    null, List::of);
            assertEquals(Optional.empty(), values.create(SPOT));

            Object read = values.open(SPOT).orElseThrow().value(askers).orElseThrow();
            assertSame(askers, read.getClass());
            assertEquals(new Spot("home", 1).toString(), read.toString());
        }
    }

    /** Loads {@link Spot} and its outer class itself and leaves the rest to the test's own loader. */
    private static final class SpotLoader extends URLClassLoader {

        SpotLoader() {
            super(new URL[] {Spot.class.getProtectionDomain().getCodeSource().getLocation()},
                    Spot.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(HostValuesTest.class.getName())) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                return loaded == null ? findClass(name) : loaded;
            }
        }
    }

    @Test
    void versionsCompareByNumber() {
        assertTrue(HostValues.compare("1.10.0", "1.9.2") > 0);
        assertTrue(HostValues.compare("", "0.0.1") < 0);
        assertTrue(HostValues.compare("1.2.0-SNAPSHOT", "1.2.0") < 0);
        assertTrue(HostValues.compare("1.2.0-SNAPSHOT", "1.1.9") > 0);
        assertEquals(0, HostValues.compare("1.2.0", "1.2.0"));
    }
}

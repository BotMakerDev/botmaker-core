// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.catalog.FacadeEntry;
import com.botmaker.plugin.api.catalog.PaletteCatalog;
import com.botmaker.plugin.api.run.Readiness;
import com.botmaker.plugin.api.run.ReportView;
import com.botmaker.plugin.api.slot.SlotEditor;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.api.toolbar.ToolbarItem;
import com.botmaker.plugin.host.ClasspathSnapshot;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;
import com.botmaker.plugin.host.PluginLoader;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.core.plugin.PluginHost.LoadedJar;
import com.botmaker.core.plugin.PluginHost.OwnedEditor;
import com.botmaker.core.plugin.PluginHost.OwnedGuide;
import com.botmaker.core.plugin.PluginHost.OwnedItem;
import com.botmaker.core.plugin.PluginHost.OwnedOverlay;
import com.botmaker.core.plugin.PluginHost.OwnedPart;
import com.botmaker.core.plugin.PluginHost.OwnedSlot;
import com.botmaker.core.plugin.PluginHost.OwnedTool;
import com.botmaker.core.plugin.PluginHost.OwnedType;
import com.botmaker.core.plugin.PluginHost.PluginBar;
import com.botmaker.core.project.PluginFiles;
import com.botmaker.shared.config.CacheDirs;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One project's bound plugins and everything composed of them (2026-11-29, plan
 * {@code 2026-11-29-run-page-and-open-bots.md} phase 0): the state {@link PluginHost} held as statics, one instance
 * per bound project, so one process can keep several bots' plugins apart. {@link PluginHost#current()} says which set
 * answers a static call; a caller holding its project asks that project's set.
 *
 * <p>Every bind and unbind runs inside {@link PluginHost#in}, so a plugin told of its project, or asked while it
 * composes, reaches this set through the statics and not the shown one.
 */
public final class PluginSet {

    /**
     * The plugin set answering right now: the bound project's, empty with none. Volatile because {@link #bind} runs
     * off the FX thread (the classpath resolve it follows does) while the readers below are called from wherever a
     * variable is constructed.
     */
    private volatile List<LoadedPlugin> plugins = List.of();

    /** The loader behind a bound set, held only so it can be closed. Null whenever the set is empty. */
    private volatile PluginLoader loader;

    /** Whether the live set is serving an open project, so {@link StudioPlugin#projectClosing()} is owed. */
    private boolean serving;

    /** The folder of the project the bound set serves, null with none: a window reopens only on the same project. */
    private Path servedDir;

    /** The bound set's classes and jars, rebuilt on every bind. */
    private volatile PluginClasses classes = new PluginClasses(List.of(), PluginHost.class.getClassLoader());

    /** The bound set's merged palette, built on first ask and dropped on every bind. */
    private volatile PluginPalette palette = new PluginPalette(List.of());

    /**
     * Memoised on the same reasoning as the palette — the merge walks every plugin and the value cells ask on every
     * keystroke — and rebuilt on every bind, which is why it is a field rather than a constant.
     */
    private volatile ValueGrammar grammar = PluginComposition.of(List.of()).grammar();

    /** Memoised beside the value catalog, and rebuilt on the same bind, for the same reason. */
    private volatile PluginSlots slots = new PluginSlots(List.of());

    /**
     * The user's choice of editor per Java type name, or empty when nothing is contested.
     *
     * <p>Held here rather than read at each walk site for the same reason the editor list is: the canvas walk has a
     * whole project to ask ({@code PluginPickers} holds a {@code CodeEditorService}) and the Parameters window's has
     * only a {@code ProjectConfig}, so a verdict read at the call site would be reachable in one of them. It is bound
     * from the open project's settings exactly as the plugin list itself is — a plugin is constructed once and serves
     * whatever is bound to it, and so is this.
     */
    private volatile Map<String, String> preferredEditors = Map.of();

    /** Memoised beside the slot editors, rebuilt on the same bind. See {@link #toolbarItems()}. */
    private volatile PluginBars bars = new PluginBars(List.of());

    /** Memoised the same way. See {@link #managedValues()}. */
    private volatile List<ManagedValue<?>> managedValues = List.of();

    /** Memoised the same way. See {@link #assistantTools()} and {@link #assistantGuides()}. */
    private volatile PluginAssistant assistant = new PluginAssistant(List.of());

    /** What the bound plugins are asked for on first need, dropped on every bind. See {@link #runOverlayParts()}. */
    private volatile PluginParts parts = new PluginParts(List.of());

    /** The holder files the bound plugins declare, rebuilt on the same bind. See {@link #pluginFiles()}. */
    private volatile List<PluginFiles.Holder> pluginFiles = List.of();

    /** What the last {@link #bind} could not load. See {@link #failures()}. */
    private volatile List<PluginLoader.PluginFailure> failures = List.of();

    /** The dev builds the last {@link #bind} bound in dev mode. See {@link #devBuilds()}. */
    private volatile List<String> devBuilds = List.of();

    /** The classpath the last {@link #bind} loaded, its gate's refusals left out. See {@link #admitted()}. */
    private volatile List<String> admittedJars = List.of();

    /** What the last {@link #bind} bound, each with its jar. See {@link #loaded()}. */
    private volatile List<LoadedJar> loadedJars = List.of();

    /**
     * The project being bound, handed to every plugin that ends up serving it.
     *
     * <p>Held only across one {@link #bind} — {@link #swap} reads it and {@link #unbind} clears it — because it is
     * the argument of a call rather than state anybody here reads. It is a field only because {@code swap} is reached
     * from three places and is where the incoming set is finally known.
     */
    private StudioServices opening;

    /** What the last rebind owes, until the UI thread reopens it or the next rebind takes it over. */
    private final AtomicReference<Owed> owed = new AtomicReference<>();

    /*
     * What the project this set serves installs for its plugins to reach (phase 0b): its values, runs, history and
     * reloads, each null with no project, and the lines its plugins wrote. Each class's statics read the current set's,
     * so closing one bot clears only its own.
     */

    /** The project's values a plugin reaches ({@link HostPluginValues#live()}), or null. */
    volatile HostPluginValues values;

    /** The project's run a plugin reaches ({@link HostRuns#live()}), or null. */
    volatile HostRuns runs;

    /** The project's history a plugin reaches ({@link HostHistory#live()}), or null. */
    volatile HostHistory history;

    /** The project a dev reload stops, binds and starts ({@link DevReloads}), or null. */
    volatile DevReloads.Project reloads;

    /** Each plugin's lines this session ({@link PluginLogs}), by coordinate. */
    final Map<PluginCoordinate, Deque<PluginLogs.Line>> logs = new ConcurrentHashMap<>();

    /** Windows a rebind closed and owes the set it bound, on the project it served. */
    private record Owed(List<PluginWindows.Kept> kept, List<LoadedPlugin> bound, StudioServices services) {}

    /** The bound plugins, each with its coordinate, name and jar; empty with no project. */
    public List<LoadedPlugin> plugins() {
        return plugins;
    }

    /** The bound plugins' instances, in the same order. */
    public List<StudioPlugin> instances() {
        return PluginHost.instancesOf(plugins);
    }

    /**
     * The bound plugin whose jar holds {@code type}, or empty for a class no plugin ships — the bot's own, the JDK's,
     * another library's. Decided by where the class was loaded from, not by its name: a jar is the one thing two
     * plugins cannot share, and the loader refuses a jar that declares two.
     */
    public Optional<LoadedPlugin> pluginOwning(Class<?> type) {
        return classes.owning(type);
    }

    /** The name a user reads for the plugin that offers facade {@code simpleName}, or empty for none. */
    public Optional<String> pluginNameFor(String simpleName) {
        return ownerOf(simpleName)
                .flatMap(facade -> pluginOwning(facade.type()))
                .map(LoadedPlugin::name);
    }

    /**
     * The name a user reads for the bound plugin whose jar holds the class {@code binaryName}, or empty for a class no
     * plugin ships or none can load (2026-09-29: the Trace tab groups the lines' writers by it). The class is looked
     * up without being initialised, so asking runs none of its code.
     */
    public Optional<String> pluginNameOwning(String binaryName) {
        return classes.nameOwning(binaryName);
    }

    /** The bound plugin {@code coordinate} names, BotMaker's two groupIds counting as one; empty for none. */
    public Optional<LoadedPlugin> plugin(PluginCoordinate coordinate) {
        if (coordinate == null) return Optional.empty();
        return plugins.stream().filter(loaded -> PluginHost.same(loaded.coordinate(), coordinate)).findFirst();
    }

    /**
     * Binds the plugins declared on {@code resolvedClasspath}, replacing whatever this set bound before, its dev
     * builds too when {@code devMode} — the project's own setting, {@code StudioProjectSettings.devMode}.
     *
     * <p>Called immediately after a project's classpath is resolved — on open, and again whenever the libraries or
     * the SDK pin change. A classpath that loads nothing binds the empty set: see the fail-open note on
     * {@link PluginHost}.
     *
     * <p>{@code services} names the project being bound, and every plugin that ends up serving it is told through
     * {@link StudioPlugin#projectOpened(StudioServices)}. It is what a plugin reads its own files out of; no
     * contribution surface takes a services argument, deliberately, because they are asked every time a window is
     * drawn. {@code null} binds with no project (the core's home plugins).
     */
    public void bind(List<String> resolvedClasspath, StudioServices services, boolean devMode) {
        PluginHost.in(this, () -> {
            // A dev build of a plugin is bound only in dev mode (ReleasedPlugins); otherwise it is reported beside
            // what failed to load.
            ReleasedPlugins.Split released = ReleasedPlugins.split(resolvedClasspath, devMode);
            // One groupId's copy of each artifact a pom names under both of BotMaker's (DuplicatePlugins): two
            // copies on one loader is a mix of the two versions, class by class.
            DuplicatePlugins.Split single = DuplicatePlugins.split(released.loadable());
            // A community plugin loads only once the user agreed to run it here (PluginGate, 2026-10-23). Asked
            // before the lock is taken: the question waits for the FX thread, which may itself be waiting on the
            // lock to unbind. A catalog plugin is its coordinate, which the catalog pins, so nothing is compared
            // after it loads (the id check went on 2026-10-27).
            PluginGate checking = PluginHost.gate();
            PluginGate.Admitted admitted = checking == null
                    ? new PluginGate.Admitted(single.loadable(), List.of())
                    : checking.admit(checking.catalog(), single.loadable(), released.dev());
            bindAdmitted(services, released, single, admitted);
        });
    }

    private synchronized void bindAdmitted(StudioServices services, ReleasedPlugins.Split released,
                                           DuplicatePlugins.Split single, PluginGate.Admitted admitted) {
        opening = services;
        PluginLoader.Loaded loaded = PluginLoader.openReporting(copies(admitted.loadable()));
        failures = concat(concat(concat(released.refused(), single.dropped()), admitted.refused()),
                loaded.failures());
        PluginLoader opened = loaded.loader();
        // Not unbind() for a classpath that would not open: it is still a project opening, and saying "no project"
        // here would leave the next close with nobody to tell.
        swap(opened, opened == null ? List.of() : opened.plugins());
        devBuilds = classes.bound(released.dev());
        admittedJars = admitted.loadable();
        loadedJars = classes.loadedJars();
        // After swap, so the grammar it keeps is the one these plugins compose.
        HostFolders.bound(plugins, admitted.loadable());
        // A bind with no project told nobody it opened, so nobody is owed its close.
        serving = services != null;
        if (owed.get() != null) PluginHost.openWindows().later(this::reopenOwed);
    }

    /**
     * {@code classpath} as a loader opens it: a dev build's class folders and {@code -SNAPSHOT} jars copied
     * ({@link ClasspathSnapshot}), so a rebuild leaves the bound plugins whole. Everything else here keeps the
     * originals, which a reload watches and a bot is written with. As it is when they cannot be copied.
     */
    private static List<String> copies(List<String> classpath) {
        try {
            List<Path> entries = classpath.stream().filter(entry -> !entry.isBlank())
                    .map(entry -> Path.of(entry).toAbsolutePath().normalize()).toList();
            return ClasspathSnapshot.of(entries, CacheDirs.cacheRoot().resolve("plugin-cp")).stream()
                    .map(Path::toString).toList();
        } catch (IOException | InvalidPathException e) {
            System.err.println("Plugins load from their build, not a copy of it: " + e.getMessage());
            return classpath;
        }
    }

    /**
     * Binds the empty set and releases the project's jars.
     *
     * <p>Closing is required rather than tidy: an open {@code URLClassLoader} keeps every jar it read open, and on
     * Windows that makes the file unreplaceable — so a project switch that skipped this would break the <em>next</em>
     * project's dependency resolve rather than this one's.
     */
    public void unbind() {
        PluginHost.in(this, this::unbindHere);
    }

    private synchronized void unbindHere() {
        opening = null;
        swap(null, List.of());
        serving = false;
        failures = List.of();
        devBuilds = List.of();
        admittedJars = List.of();
        loadedJars = List.of();
    }

    /**
     * Every bound plugin that came from a jar in the Maven repository layout, with that jar — empty before a project
     * binds. Rebuilt on every {@link #bind}.
     */
    public List<LoadedJar> loaded() {
        return loadedJars;
    }

    /**
     * The classpath the last {@link #bind} loaded: the dev builds dev mode let through, one copy of each artifact, and
     * no plugin its gate refused. Empty with no project. A dev reload's trial loads exactly this ({@link DevReloads}),
     * so it constructs no plugin the user did not agree to run.
     */
    public List<String> admitted() {
        return admittedJars;
    }

    /**
     * The dev builds the last {@link #bind} let through because the project is in dev mode, each as
     * {@code <artifact> <version>}: empty outside dev mode, and empty in it when the pom pins only releases.
     */
    public List<String> devBuilds() {
        return devBuilds;
    }

    /**
     * The plugins on the project's classpath that did not load, and why — empty when everything did.
     *
     * <p><b>This is the missing half of three incidents in a row</b>, each of which reads the same way in the record:
     * <i>an empty palette and one line on stderr</i>. A plugin that will not load is caught here on purpose — a
     * classpath with no plugin on it is an ordinary state and must not stop a project opening — and until 2026-09-06
     * being caught was the end of it. Nothing above this layer could tell <i>the project pins no plugin</i> from
     * <i>the project pins a plugin that is broken</i>, which are the same screen and completely different problems.
     *
     * <p>Rebuilt on every {@link #bind} and cleared by {@link #unbind}, exactly like the catalogs: it describes the
     * classpath currently bound and nothing else.
     */
    public List<PluginLoader.PluginFailure> failures() {
        return failures;
    }

    private void swap(PluginLoader opened, List<LoadedPlugin> bound) {
        PluginComposition composed = PluginComposition.of(bound);
        ValueGrammar merged = composed.grammar();
        bound = composed.bound();
        if (!composed.rejected().isEmpty()) {
            // A plugin that cannot compose is dropped on its own, and every plugin beside it still binds. Until
            // 2026-09-19 one clash threw out of the fold and the whole project fell back to the bundled set — which is
            // empty, so a project pinning an SDK older than the release that moved the nine JDK value types into
            // plugin-basics, plus basics itself, lost *every* editor it had and said so on stderr alone. Reported
            // rather than printed for the reason `failures()` exists.
            failures = concat(failures, composed.rejected());
        }
        // The plugins' windows first, while their classes still load: one left open ran them on the closed loader
        // (2026-11-24, NoClassDefFoundError: GoalsView), and its close handlers are its plugin's own code.
        // A bind before this one may still owe its windows: they are this one's to reopen now.
        Owed unopened = owed.getAndSet(null);
        List<PluginWindows.Kept> kept = new ArrayList<>(unopened == null ? List.of() : unopened.kept());
        kept.addAll(PluginHost.openWindows().closeAll(this));
        Path was = servedDir;
        servedDir = dirOf(opening);
        // Before anything is replaced, and before the outgoing loader is closed at the end of this method: a plugin
        // releasing a port or a nested display has to be able to run its own code to do it.
        if (serving) PluginCalls.closeOutgoing(plugins);
        // After the outgoing set has been told, never before: one plugin may serve both projects, and being handed
        // the new one while it still believes it holds the old is how a release runs against the wrong project's
        // paths.
        PluginHost.openIncoming(bound, opening);

        PluginLoader previous = loader;
        loader = opened;
        plugins = bound;
        classes = new PluginClasses(bound, classLoader());
        grammar = merged;
        slots = new PluginSlots(bound);
        bars = new PluginBars(bound);
        managedValues = PluginDeclarations.mergeManagedValues(bound);
        assistant = new PluginAssistant(bound);
        parts = new PluginParts(bound);
        pluginFiles = PluginFiles.holdersOf(bound);
        palette = new PluginPalette(bound);
        if (previous != null) previous.close();
        // Reopened only on the project they were of: after a switch, a window of the old one has nothing to show.
        // Asked once the bind is whole (bindAdmitted), so a reopened window reads this bind's folders and jars.
        if (!kept.isEmpty() && was != null && was.equals(servedDir)) {
            owed.set(new Owed(List.copyOf(kept), bound, opening));
        }
    }

    /** Reopens what is owed, on the UI thread; a bind since has taken it over, and asks again itself. */
    private void reopenOwed() {
        Owed now = owed.get();
        if (now == null || now.bound() != plugins || !owed.compareAndSet(now, null)) return;
        PluginHost.in(this, () -> PluginCalls.reopen(now.kept(), now.bound(), now.services()));
    }

    /** {@code services}' project folder, absolute and normal, so two binds of one project compare equal. */
    private static Path dirOf(StudioServices services) {
        Path dir = services == null ? null : services.projectDir();
        return dir == null ? null : dir.toAbsolutePath().normalize();
    }

    /**
     * The value grammar over every type the bound plugins declare — what reads a value out of a user's Java and
     * writes one back, for every plugin at once.
     *
     * <p>Two plugins declaring one type is refused at bind rather than resolved: first-wins would make a project open
     * differently depending on load order, which is the one failure a user could never diagnose. See
     * {@link PluginComposition#of}.
     */
    public ValueGrammar grammar() {
        return grammar;
    }

    /**
     * The loader the serving plugins came from — the project's, or the host's own with none bound. A call or a type a
     * plugin's editor asks about is loaded here, so the {@code Class} it compares against is one that plugin could
     * have named.
     */
    public ClassLoader classLoader() {
        PluginLoader bound = loader;
        return bound != null ? bound.classLoader() : PluginHost.class.getClassLoader();
    }

    /**
     * Every loaded plugin's slot editors, in plugin order, for a value the host is about to render.
     *
     * <p>Consulted <b>after</b> the host's own built-in editors, which is the rule {@link StudioPlugin#slotEditors()}
     * states: a slot holding a project variable stays a variable no matter what a plugin claims about its type.
     *
     * <p>Memoised for the same reason the value catalog is — this is asked once per row of the Parameters window and
     * once per slot the code editor draws — and cleared on {@link #bind}, since a plugin that has just been unloaded
     * must stop offering editors that would run on a dead classloader.
     */
    public List<SlotEditor> slotEditors() {
        return slots.editors();
    }

    /** Every loaded plugin's slot editors with their owner, in plugin order. */
    public List<OwnedEditor> ownedSlotEditors() {
        return slots.ownedEditors();
    }

    /**
     * Every slot claimant, in plugin order, a filled type in its plugin's place: what a UI turns into the editors a
     * contest orders (a filled type's pill is drawn by the UI; the host draws nothing, so it runs with no UI). The
     * same list until the next bind, so a UI may cache what it builds from it by identity.
     */
    public List<OwnedSlot> ownedSlots() {
        return slots.owned();
    }

    /** Every bound plugin's declared types, in plugin order; one that throws costs only its own. */
    public List<OwnedType> ownedTypes() {
        return PluginDeclarations.ownedTypes(plugins);
    }

    /** Binds the project's editor verdicts. Called wherever its settings become the current ones. */
    public void preferEditors(Map<String, String> byTypeName) {
        preferredEditors = byTypeName == null ? Map.of() : Map.copyOf(byTypeName);
    }

    /**
     * The plugin coordinate ({@code groupId:artifactId}) the user chose to draw {@code typeName}, or {@code null} for
     * no verdict.
     *
     * @param typeName the fully qualified Java type — {@code ResolvedType.qualifiedName()} on the canvas,
     *                 {@code ValueType.javaName()} in the Parameters window, which is one key space on purpose: a
     *                 verdict given on a block applies to the row
     */
    public String preferredEditorFor(String typeName) {
        return typeName == null || typeName.isBlank() ? null : preferredEditors.get(typeName);
    }

    /**
     * Every loaded plugin's toolbar items, sorted into the order the bar draws them.
     *
     * <p>Sorted here rather than at render time because the order is a property of the <em>set</em>, not of the bar:
     * the contributing plugin's name, then its coordinate, then the item's own {@code order}, then its id. The plugin
     * comes first because the bar gives each plugin a tab of its own (2026-10-28), and the coordinate is what stops
     * two plugins of one name depending on which one the loader happened to find first — the same reasoning that
     * makes the value catalog refuse a clash instead of letting the winner be decided by load order.
     *
     * <p>Studio's own items are <b>not</b> here. They are added by the toolbar itself, on a row of their own.
     */
    public List<ToolbarItem> toolbarItems() {
        return bars.items();
    }

    /** Every loaded plugin's bar items, one {@link PluginBar} per plugin that has any, by name. */
    public List<PluginBar> barItemsByPlugin() {
        return bars.byPlugin();
    }

    /**
     * Every loaded plugin's {@link ToolbarItem.Place#OVERLAY} items, in the merged order: what the overlay editor's
     * Actions tab draws. The bar never shows one — its subject is the window the panel is beside.
     */
    public List<ToolbarItem> overlayItems() {
        return bars.overlayItems();
    }

    /** Every loaded plugin's toolbar items with their owner, in {@link #toolbarItems()}' order. */
    public List<OwnedItem> ownedToolbarItems() {
        return bars.owned();
    }

    /**
     * The Java a fresh value of the class named exactly {@code canonicalName} starts as — fully qualified — or
     * {@code null} when no bound plugin declares it.
     *
     * <p>Asked on every seed and never memoised: {@code PluginType.fresh()} may read the plugin's live state, and the
     * SDK's capture source is the project's <em>current</em> one. It was {@code sourceSeeds()} until 2026-09-22 — the
     * same answer as Java text a plugin typed, which javac never looked at; now the plugin hands over a value and the
     * grammar writes it.
     */
    public String freshInitializer(String canonicalName) {
        return grammar.named(canonicalName).flatMap(grammar::freshInitializer).map(JavaValue::source).orElse(null);
    }

    /**
     * The values the bound plugins maintain through their own windows — what {@code LockResolver} asks before letting
     * the canvas edit a managed method or class. Empty with no project, so nothing is locked by it.
     */
    public List<ManagedValue<?>> managedValues() {
        return managedValues;
    }

    /**
     * The files the bound plugins own in a bot — each {@code plugins/<segment>/<Holder>.java} a plugin's managed
     * values name — which {@code LockResolver} locks on the canvas and the explorer marks. Empty with no project, so
     * no file is a plugin's.
     */
    public List<PluginFiles.Holder> pluginFiles() {
        return pluginFiles;
    }

    /**
     * Every bound plugin's part of the run overlay, in plugin order; a part whose id its plugin already used is
     * dropped, and a plugin that cannot list its parts costs only itself.
     */
    public List<OwnedPart> runOverlayParts() {
        return parts.runOverlayParts();
    }

    /**
     * Whether the project's bot can start now (2026-10-25): every bound plugin's {@link Readiness}, the least ready
     * shown, the first plugin's among equals; empty when none has anything to say. Blocking — each plugin may read
     * files or list windows — so never on the FX thread. A plugin whose check throws costs its own answer.
     */
    public Optional<Readiness> readiness() {
        return parts.readiness();
    }

    /**
     * Every bound plugin's report views, in plugin order; one whose title an earlier plugin's view took is dropped,
     * and a plugin that cannot list its views (one built on an older contract included) costs only itself.
     */
    public List<ReportView> reportViews() {
        return parts.reportViews();
    }

    /**
     * Every bound plugin's part of the overlay editor, in plugin order. A plugin that declared none, or whose supplier
     * throws, costs only itself.
     */
    public List<OwnedOverlay> overlayParts() {
        return parts.overlayParts();
    }

    /** Every bound plugin's assistant tools, in plugin order, asked for once per bind. */
    public List<OwnedTool> assistantTools() {
        return assistant.tools();
    }

    /** Every bound plugin's guide that says something, in plugin order, asked for once per bind. */
    public List<OwnedGuide> assistantGuides() {
        return assistant.guides();
    }

    /**
     * The palette every bound plugin offers, merged. {@link PaletteCatalog#mergedWith} is additive on purpose: a
     * plugin curates its own surface and has no business removing another's.
     *
     * <p>No version argument since 2026-09-22. It took the SDK version the pom pinned, and no plugin ever read it:
     * the plugin answering is the one inside the pinned jar already, which is what {@link #bind} is for.
     */
    public PaletteCatalog catalogFor() {
        return palette.catalog();
    }

    /**
     * The packages the loaded plugins catalogue types in — what the type index treats as offerable library surface,
     * and everything outside it is scanned for resolution but kept out of the menus.
     *
     * <p><b>It was the literal set of the SDK's {@code api} package until 2026-09-02</b>, on
     * {@code TypeSummaryManager}, which is the editor holding one plugin's package name on that plugin's behalf.
     * Asking the catalog is strictly better than a list: a plugin that puts its API in two packages gets both, and a
     * plugin nobody wrote yet gets its own without an edit here.
     *
     * <p>Empty when no plugin is loaded, which is the honest answer — with nothing catalogued there is no curated
     * surface, and the menus fall back to everything the bot's own classpath resolves.
     */
    public Set<String> cataloguedPackages() {
        return palette.cataloguedPackages();
    }

    /**
     * The facade with this simple name, if exactly one plugin offers it.
     *
     * <p>The import path's question, and the reason a catalog holds real {@link Class} objects rather than names: this
     * is what decides that {@code Point} in a bot's source means the SDK's and not {@code java.awt}'s. Empty when no
     * plugin owns the name — the honest answer, and the one that leaves an unrecognised import alone rather than
     * repointing it at a plausible guess.
     */
    public Optional<FacadeEntry> ownerOf(String simpleName) {
        return palette.ownerOf(simpleName);
    }

    /**
     * The jars and class directories the bound plugins were loaded from. A library class in one of them is a
     * plugin's, reached through its catalogue or not at all — the library lists leave it out (2026-09-30:
     * {@code Debug} and {@code BotSettings} came back through "Java &amp; Libraries" once the class dropdown stopped
     * listing them).
     */
    public Set<Path> pluginJars() {
        return classes.jars();
    }

    /**
     * Whether the class {@code binaryName} ships in a bound plugin's jar. Looked up without being initialised, once
     * per name per bind; false for a name no plugin's loader can find.
     */
    public boolean shipsInPlugin(String binaryName) {
        return classes.ships(binaryName);
    }

    /** {@code first} then {@code second}, as one immutable list. */
    private static List<PluginLoader.PluginFailure> concat(List<PluginLoader.PluginFailure> first,
                                                           List<PluginLoader.PluginFailure> second) {
        List<PluginLoader.PluginFailure> all = new ArrayList<>(first);
        all.addAll(second);
        return List.copyOf(all);
    }
}

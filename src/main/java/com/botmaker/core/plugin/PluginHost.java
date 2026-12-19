// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.assist.AssistantTool;
import com.botmaker.plugin.api.overlay.OverlayPart;
import com.botmaker.plugin.api.run.Readiness;
import com.botmaker.plugin.api.run.ReportView;
import com.botmaker.plugin.api.run.RunOverlayPart;
import com.botmaker.plugin.api.slot.SlotEditor;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.api.toolbar.ToolbarItem;
import com.botmaker.plugin.api.catalog.FacadeEntry;
import com.botmaker.plugin.api.catalog.MemberId;
import com.botmaker.plugin.api.catalog.PaletteCatalog;
import com.botmaker.plugin.api.palette.PaletteSteps;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.PluginCoordinate;
import com.botmaker.plugin.host.PluginLoader;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.java.parse.SourceSet;
import com.botmaker.core.project.PluginFiles;
import org.eclipse.jdt.core.dom.CompilationUnit;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The plugins this Studio has loaded, and the one place their contributions are composed.
 *
 * <p><b>Plugins are declared, never named here.</b> Nothing in this package writes down an implementation
 * class: each jar's own pom names its plugin ({@code botmaker.plugin}, 2026-10-27), {@link PluginLoader} hands
 * back each one as a {@link LoadedPlugin} — its coordinate, name, jar and instance — and every call from here on
 * is javac-checked against the contract. A plugin is its coordinate: every owner below is keyed by it. The SDK
 * reaches this list exactly as a third-party plugin would — it is Studio's plugin #1 and gets no back door.
 *
 * <p><b>The set is bound per project, and that is what makes the pin real.</b> {@link #bind} builds a
 * {@link PluginLoader} over the project's <em>resolved artifacts</em>, so the plugin answering for a bot
 * pinned to SDK 1.1.0 is the one inside that jar. That loader lived in this package until 2026-08-28 and is
 * now {@code botmaker-plugin-host}: Studio is no longer the only host, and the delegation split it makes is
 * the last code here that should exist in two copies. What stayed is everything below — the swap and the two
 * catalogs — because all of it is about <em>Studio's</em> open project. With no project open, or a classpath
 * that loads nothing, the set is empty: Studio bundles no plugin (the bundled set was always empty, and was
 * dropped on 2026-10-27).
 *
 * <p><b>Fail-open, in one direction only.</b> An empty classpath, a jar whose pom names no plugin, a plugin
 * whose constructor throws: each is reported ({@link #failures()}) and the rest bind. A type no plugin declares
 * is read as unknown and its value is preserved read-only. {@link #grammar()} must never throw, whatever the
 * state of the loader.
 *
 * <h2>Two catalogs, and the difference matters</h2>
 *
 * <p>{@link #catalogFor()} answers for <em>the project's own plugins</em>: a bot compiles against the
 * plugin jars named in its pom, which are routinely older than anything this Studio has seen, and the
 * palette must describe those jars. It took the pinned SDK version as an argument until 2026-09-22; no
 * plugin ever read it, because the bound set already <em>is</em> the pinned jar.
 *
 * <p>{@link #bundled()} answers for the plugin jars Studio itself was compiled against, and has exactly one
 * legitimate use: resolving a bare simple name to a fully-qualified one when there is no project in hand
 * (an import repair, a paste, a rewrite built from a bare {@link java.lang.String}). It replaced
 * {@code palette.SdkType}, a hand-mirrored enum of the SDK's class list which had the same scope and the
 * same job but no author but us — a class renamed in the SDK broke a menu at runtime instead of this build.
 *
 * <p>Each plugin's share is its {@code catalog()}, read from its palette steps. It is memoised, because a catalog
 * reflects on every offered class and the menus ask on every open.
 *
 * <h2>One set per project</h2>
 *
 * <p>The state is a {@link PluginSet} per bound project since 2026-11-29 (plan
 * {@code 2026-11-29-run-page-and-open-bots.md} phase 0), so one process keeps several bots' plugins apart. Each static
 * below answers for {@link #current()}: the set {@link #in} bound for the work in hand, else the {@link #show shown}
 * one, which is the process's own until a host shows another. A caller holding its project asks that project's set.
 * What stays here is the process's: the records, the gate and the windows.
 */
public final class PluginHost {

    private PluginHost() {}

    /** The process's own set: what a host binds that shows no set of its own (Studio today, the core's home plugins). */
    private static final PluginSet PROCESS = new PluginSet();

    /** The set answering where no work bound one: the process's own until a host {@link #show}s another. */
    private static volatile PluginSet shown = PROCESS;

    /** The set bound for the work in hand, by {@link #in}. */
    private static final ScopedValue<PluginSet> WORK = ScopedValue.newInstance();

    /** The set a static call answers for now: the one {@link #in} bound on this thread, else the shown one. */
    public static PluginSet current() {
        return WORK.isBound() ? WORK.get() : shown;
    }

    /** The set this thread's work runs in ({@link #in}), or empty outside one: no project asked. */
    public static Optional<PluginSet> working() {
        return WORK.isBound() ? Optional.of(WORK.get()) : Optional.empty();
    }

    /** The set shown where no work bound one. */
    public static PluginSet shown() {
        return shown;
    }

    /** Makes {@code set} the one answering where no work bound one; {@code null} shows the process's own again. */
    public static void show(PluginSet set) {
        shown = set == null ? PROCESS : set;
    }

    /** Runs {@code work} with {@code set} answering every static call made on this thread for its extent. */
    public static void in(PluginSet set, Runnable work) {
        ScopedValue.where(WORK, set).run(work);
    }

    /** {@link #in(PluginSet, Runnable)} for work with an answer. */
    public static <T> T in(PluginSet set, Supplier<T> work) {
        return ScopedValue.where(WORK, set).call(work::get);
    }

    /** The plugins' open windows; {@link PluginWindows#NONE} until a client with a screen sets them ({@link #windows}). */
    private static volatile PluginWindows windows = PluginWindows.NONE;

    /** What each bind checks against the catalog; none until Studio installs one ({@link #guard}). */
    private static volatile PluginGate gate;

    /** The current set's bound plugins, each with its coordinate, name and jar; empty with no project. */
    public static List<LoadedPlugin> plugins() {
        return current().plugins();
    }

    /** The current set's plugins' instances, in the same order. */
    public static List<StudioPlugin> instances() {
        return current().instances();
    }

    /** {@code set}'s instances, in order. */
    public static List<StudioPlugin> instancesOf(List<LoadedPlugin> set) {
        return set.stream().map(LoadedPlugin::plugin).toList();
    }

    /**
     * The bound plugin calling the host now: the one whose class is nearest on this thread's stack; empty for a call
     * the host makes itself. How a host facility answers each plugin its own ({@link PluginLogs}, a plugin's
     * resources folder).
     */
    public static Optional<LoadedPlugin> calling() {
        PluginSet set = current();
        return CALLERS.walk(frames -> frames
                .map(StackWalker.StackFrame::getDeclaringClass)
                .map(set::pluginOwning)
                .flatMap(Optional::stream)
                .findFirst());
    }

    private static final StackWalker CALLERS = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** {@link PluginSet#pluginOwning} of the current set. */
    public static Optional<LoadedPlugin> pluginOwning(Class<?> type) {
        return current().pluginOwning(type);
    }

    /** {@link PluginSet#pluginNameFor} of the current set. */
    public static Optional<String> pluginNameFor(String simpleName) {
        return current().pluginNameFor(simpleName);
    }

    /** {@link PluginSet#pluginNameOwning} of the current set. */
    public static Optional<String> pluginNameOwning(String binaryName) {
        return current().pluginNameOwning(binaryName);
    }

    /** {@link PluginSet#plugin} of the current set. */
    public static Optional<LoadedPlugin> plugin(PluginCoordinate coordinate) {
        return current().plugin(coordinate);
    }

    /** Whether two coordinates name one plugin: BotMaker's two groupIds count as one (DuplicatePlugins). */
    public static boolean same(PluginCoordinate a, PluginCoordinate b) {
        return a != null && b != null
                && DuplicatePlugins.sameArtifact(a.groupId(), a.artifactId(), b.groupId(), b.artifactId());
    }

    /** Binds {@code resolvedClasspath}'s plugins into the current set, for {@code services}' project. See {@link PluginSet#bind}. */
    public static void bind(List<String> resolvedClasspath, StudioServices services) {
        bind(resolvedClasspath, services, false);
    }

    /** {@link #bind(List, StudioServices)}, binding the classpath's dev builds too when {@code devMode}. */
    public static void bind(List<String> resolvedClasspath, StudioServices services, boolean devMode) {
        current().bind(resolvedClasspath, services, devMode);
    }

    /**
     * Binds the plugins on {@code resolvedClasspath} with no project open: the core's home plugins, the catalog's
     * (2026-11-10). No plugin is told a project opened; the next project's {@link #bind} replaces them.
     */
    public static void bindHome(List<String> resolvedClasspath, boolean devMode) {
        bind(resolvedClasspath, null, devMode);
    }

    /**
     * Makes every later bind ask before a community plugin loads ({@link PluginGate}). Studio calls it once at start;
     * a host that never does binds as before.
     */
    public static void guard(PluginGate checking) {
        gate = checking;
    }

    /** The gate every bind asks; null with none installed. */
    static PluginGate gate() {
        return gate;
    }

    /**
     * Makes every later rebind close the plugins' own windows before their loader closes, and reopen them on the new
     * copies when the same project binds again ({@link PluginWindows}). Studio calls it once at start; the core has no
     * window.
     */
    public static void windows(PluginWindows open) {
        windows = open == null ? PluginWindows.NONE : open;
    }

    /** The plugins' open windows, which every rebind closes first. */
    static PluginWindows openWindows() {
        return windows;
    }

    /**
     * A bound plugin and the resolved jar it came from — what the Installed tab says is <i>loaded</i>, so a
     * user can tell a dev build from a release without guessing.
     *
     * @param coordinate the plugin's identity, its pom's {@code groupId:artifactId}
     * @param jar        the classpath entry, in the Maven repository layout
     */
    public record LoadedJar(PluginCoordinate coordinate, String name, String jar) {

        /** The jar's version directory: {@code 1.3.1-SNAPSHOT}, {@code v1.2.3}. */
        public String version() {
            return ReleasedPlugins.versionOf(Path.of(jar));
        }

        /** Whether the jar is a build only this machine has. */
        public boolean dev() {
            return ReleasedPlugins.isDevVersion(version());
        }

        /** Whether this is {@code groupId:artifactId}'s plugin, BotMaker's two groupIds counting as one. */
        public boolean isOf(String groupId, String artifactId) {
            return DuplicatePlugins.sameArtifact(coordinate.groupId(), coordinate.artifactId(), groupId, artifactId);
        }

        /** Which of BotMaker's two groupIds the jar is under, or {@code ""} for another publisher's. */
        public String groupId() {
            return DuplicatePlugins.groupOf(Path.of(jar));
        }

        /** Whether the jar is under the {@code ~/.m2}-style layout at all, rather than a bundled class folder. */
        boolean inRepository() {
            return !version().isEmpty() && Path.of(jar).getFileName().toString().endsWith(".jar");
        }
    }

    /** {@link PluginSet#loaded} of the current set. */
    public static List<LoadedJar> loaded() {
        return current().loaded();
    }

    /** Unbinds the current set. See {@link PluginSet#unbind}. */
    public static void unbind() {
        current().unbind();
    }

    /** {@link PluginSet#admitted} of the current set. */
    public static List<String> admitted() {
        return current().admitted();
    }

    /** {@link PluginSet#devBuilds} of the current set. */
    public static List<String> devBuilds() {
        return current().devBuilds();
    }

    /** {@link PluginSet#failures} of the current set. */
    public static List<PluginLoader.PluginFailure> failures() {
        return current().failures();
    }

    /**
     * Tells the plugins about to serve a project which project it is.
     *
     * <p>The mirror of {@link PluginCalls#closeOutgoing}, and total in the same way: a plugin that throws on the way in
     * must not stop the next plugin from being told, and must not stop the project from opening. A plugin
     * that refuses the project simply has no project — its data surfaces answer nothing, which is what an
     * uninstalled plugin's do anyway.
     *
     * <p>Nobody is told on {@link #unbind}, and that is not an omission: there is no project to name, and
     * every plugin that was serving one has just had {@link StudioPlugin#projectClosing()}, which is the
     * statement that it is over. A plugin holds no project between binds.
     */
    public static void openIncoming(List<LoadedPlugin> incoming, StudioServices services) {
        PluginCalls.openIncoming(incoming, services);
    }

    /** {@link PluginSet#grammar} of the current set; never throws. */
    public static ValueGrammar grammar() {
        return current().grammar();
    }

    /**
     * The grammar {@code plugins} would compose if they were bound — what an upgrade reads a bot through with the
     * target jar loaded beside the bound one (2026-10-11), so a value is read and written as that jar's classes.
     */
    public static ValueGrammar grammarOf(List<LoadedPlugin> plugins) {
        return PluginComposition.of(plugins).grammar();
    }

    /** {@link PluginSet#classLoader} of the current set. */
    public static ClassLoader classLoader() {
        return current().classLoader();
    }

    /** {@link PluginSet#slotEditors} of the current set. */
    public static List<SlotEditor> slotEditors() {
        return current().slotEditors();
    }

    /** What claims a slot, with the plugin it came from: an editor, or a filled type a UI draws. */
    public sealed interface OwnedSlot permits OwnedEditor, OwnedFilled {
        PluginCoordinate plugin();
        String pluginName();
    }

    /**
     * One plugin's editor, with the plugin it came from.
     *
     * <p>{@link SlotEditor} carries no id — correctly, since an editor is a widget and not a contribution
     * record — so ownership is the merge's to remember. Nothing needed it until a user had to be shown
     * <em>which</em> plugin is drawing their value, in the UI's <i>Edit with</i> menu.
     */
    public record OwnedEditor(PluginCoordinate plugin, String pluginName, SlotEditor editor) implements OwnedSlot {

        /** The plugin as a verdict names it ({@link #preferredEditorFor}): {@code groupId:artifactId}. */
        public String pluginKey() {
            return plugin.toString();
        }
    }

    /** A type the host declares for one plugin's {@code fills} step, with that plugin. */
    public record OwnedFilled(PluginCoordinate plugin, String pluginName, FilledType<?> type) implements OwnedSlot {}

    /** {@link PluginSet#ownedSlotEditors} of the current set. */
    public static List<OwnedEditor> ownedSlotEditors() {
        return current().ownedSlotEditors();
    }

    /** {@link PluginSet#ownedSlots} of the current set. */
    public static List<OwnedSlot> ownedSlots() {
        return current().ownedSlots();
    }

    /** A type a plugin declares, with that plugin — what the type chooser groups its list by. */
    public record OwnedType(PluginCoordinate plugin, String pluginName, Class<?> type) {}

    /** {@link PluginSet#ownedTypes} of the current set. */
    public static List<OwnedType> ownedTypes() {
        return current().ownedTypes();
    }

    /** Binds the open project's editor verdicts into the current set. */
    public static void preferEditors(Map<String, String> byTypeName) {
        current().preferEditors(byTypeName);
    }

    /** {@link PluginSet#preferredEditorFor} of the current set. */
    public static String preferredEditorFor(String typeName) {
        return current().preferredEditorFor(typeName);
    }

    /** {@link PluginSet#toolbarItems} of the current set. */
    public static List<ToolbarItem> toolbarItems() {
        return current().toolbarItems();
    }

    /**
     * One plugin's tab on the bar: whose it is, its jar (for the icon), and its {@link ToolbarItem.Place#BAR}
     * items in order. A plugin with no bar item has no tab and so is not here.
     */
    public record PluginBar(PluginCoordinate plugin, String name, Path jar, List<ToolbarItem> items) {
        public PluginBar {
            // A tab needs a label, and a pom with no <name> still has its coordinate.
            if (name == null || name.isBlank()) name = plugin.toString();
            items = List.copyOf(items);
        }
    }

    /** {@link PluginSet#barItemsByPlugin} of the current set. */
    public static List<PluginBar> barItemsByPlugin() {
        return current().barItemsByPlugin();
    }

    /** {@link PluginSet#overlayItems} of the current set. */
    public static List<ToolbarItem> overlayItems() {
        return current().overlayItems();
    }

    /** {@link PluginSet#freshInitializer} of the current set. */
    public static String freshInitializer(String canonicalName) {
        return current().freshInitializer(canonicalName);
    }

    /**
     * A view of no source file that answers what the current set knows about types: the qualified name a facade
     * claims, and a type's fresh value. It serves a writer that has no project view, such as the palette's
     * defaults, so it does not lose the plugins' seeds.
     */
    public static SourceSet typesOnly() {
        return TYPES_ONLY;
    }

    private static final SourceSet TYPES_ONLY = new SourceSet() {
        @Override public Stream<Path> files() { return Stream.empty(); }
        @Override public Optional<CompilationUnit> unit(Path file) { return Optional.empty(); }
        @Override public Optional<String> text(Path file) { return Optional.empty(); }
        @Override public List<String> classpath() { return List.of(); }
        @Override public Path sourceRoot() { return null; }
        @Override public JavaLevel level() { return JavaLevel.LATEST; }
        @Override public Optional<String> ownerOf(String simpleName) {
            return Optional.ofNullable(qualifiedName(simpleName));
        }
        @Override public Optional<String> freshValue(String canonicalName) {
            return Optional.ofNullable(freshInitializer(canonicalName));
        }
    };

    /** {@link PluginSet#managedValues} of the current set. */
    public static List<ManagedValue<?>> managedValues() {
        return current().managedValues();
    }

    /** {@link PluginSet#pluginFiles} of the current set. */
    public static List<PluginFiles.Holder> pluginFiles() {
        return current().pluginFiles();
    }

    /** A run overlay part with the plugin that offered it. */
    public record OwnedPart(PluginCoordinate plugin, RunOverlayPart part) {}

    /** {@link PluginSet#runOverlayParts} of the current set. */
    public static List<OwnedPart> runOverlayParts() {
        return current().runOverlayParts();
    }

    /** {@link PluginSet#readiness} of the current set; blocking, never on the FX thread. */
    public static Optional<Readiness> readiness() {
        return current().readiness();
    }

    /** {@link PluginSet#reportViews} of the current set. */
    public static List<ReportView> reportViews() {
        return current().reportViews();
    }

    /** An overlay editor part with the plugin that declared it. */
    public record OwnedOverlay(PluginCoordinate plugin, String pluginName, OverlayPart part) {}

    /** {@link PluginSet#overlayParts} of the current set. */
    public static List<OwnedOverlay> overlayParts() {
        return current().overlayParts();
    }

    /** An assistant tool with the plugin that offered it. */
    public record OwnedTool(PluginCoordinate plugin, String pluginName, AssistantTool<?> tool) {}

    /** {@link PluginSet#assistantTools} of the current set. */
    public static List<OwnedTool> assistantTools() {
        return current().assistantTools();
    }

    /** A plugin's guide to the bot it expects, with the plugin that wrote it. */
    public record OwnedGuide(String pluginName, String text) {}

    /** {@link PluginSet#assistantGuides} of the current set. */
    public static List<OwnedGuide> assistantGuides() {
        return current().assistantGuides();
    }

    /**
     * A toolbar item with the plugin that offered it and that plugin's jar — what lets the bar give each
     * plugin a tab of its own, with its icon (2026-10-28).
     */
    public record OwnedItem(PluginCoordinate plugin, String pluginName, Path jar, ToolbarItem item) {}

    /** {@link PluginSet#ownedToolbarItems} of the current set. */
    public static List<OwnedItem> ownedToolbarItems() {
        return current().ownedToolbarItems();
    }

    /** {@link PluginSet#catalogFor} of the current set. */
    public static PaletteCatalog catalogFor() {
        return current().catalogFor();
    }

    /**
     * The same palette, read as "which names does a plugin own?" rather than "which members should we
     * offer". Two names for one answer, kept apart because the two questions are: recognition is asked with
     * no project in hand, and curation is not.
     */
    public static PaletteCatalog bundled() {
        return catalogFor();
    }

    /** {@link PluginSet#cataloguedPackages} of the current set. */
    public static Set<String> cataloguedPackages() {
        return current().cataloguedPackages();
    }

    /** {@link PluginSet#ownerOf} of the current set. */
    public static Optional<FacadeEntry> ownerOf(String simpleName) {
        return current().ownerOf(simpleName);
    }

    /** The fully-qualified name a plugin owns for {@code simpleName}, or {@code null}. */
    public static String qualifiedName(String simpleName) {
        return ownerOf(simpleName).map(FacadeEntry::qualifiedName).orElse(null);
    }

    /**
     * True when {@code simpleClassName} names a facade — a class a call can be <em>made on</em>, hidden ones
     * included. This is <b>recognition</b>, not curation: it is what tells a placed {@code Mouse.click(…)}
     * apart from a call on a class the user wrote, so it reads the bundled catalog and never a project's pin.
     * A call whose facade this build has never heard of renders as a generic library call, which is right.
     */
    public static boolean isFacadeClass(String simpleClassName) {
        return ownerOf(simpleClassName).isPresent();
    }

    /** The facades the insert menus show, in declaration order — the bundled superset. */
    public static List<FacadeEntry> menuFacades() {
        return bundled().offeredFacades();
    }

    /**
     * What the current set's palettes say of a run's trace: the calls left out of it ({@code untraced}) and those
     * whose result was read off the screen ({@code readsScreen}). A palette that cannot be read marks nothing.
     */
    public record TraceMarks(Set<MemberId> untraced, Set<MemberId> readsScreen) {
        public TraceMarks {
            untraced = Set.copyOf(untraced);
            readsScreen = Set.copyOf(readsScreen);
        }
    }

    /** {@link TraceMarks} of the current set's plugins. */
    public static TraceMarks traceMarks() {
        Set<MemberId> untraced = new HashSet<>();
        Set<MemberId> readsScreen = new HashSet<>();
        for (LoadedPlugin plugin : plugins()) {
            PaletteSteps steps = PluginCalls.quietly(plugin, "build its palette", () -> plugin.plugin().palette());
            if (steps == null) continue;
            untraced.addAll(steps.untraced());
            readsScreen.addAll(steps.readsScreen());
        }
        return new TraceMarks(untraced, readsScreen);
    }

    /**
     * Simple names of the offered facades, alphabetically — for the class dropdowns, which stay
     * {@code String}-valued on purpose: the scope they display can also be a class the user wrote, which no
     * catalog entry can name. Offered only since 2026-09-30: the dropdown listed every catalogued type, value
     * types and plumbing included, so {@code ActivityContext} and {@code Debug} sat beside {@code Mouse}.
     */
    public static List<String> facadeNames() {
        return menuFacades().stream()
                .map(FacadeEntry::simpleName)
                .toList();
    }

    /** {@link PluginSet#pluginJars} of the current set. */
    public static Set<Path> pluginJars() {
        return current().pluginJars();
    }

    /** {@link PluginSet#shipsInPlugin} of the current set. */
    public static boolean shipsInPlugin(String binaryName) {
        return current().shipsInPlugin(binaryName);
    }
}

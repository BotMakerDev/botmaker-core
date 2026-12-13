// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.Dialogs;
import com.botmaker.plugin.api.History;
import com.botmaker.plugin.api.PluginLog;
import com.botmaker.plugin.api.Runs;
import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.Theme;
import com.botmaker.plugin.api.run.BotCalls;
import com.botmaker.plugin.api.run.DevReload;
import com.botmaker.plugin.api.run.LiveRuns;
import com.botmaker.plugin.api.run.RunEntry;
import com.botmaker.plugin.api.run.SideRuns;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.api.source.ParameterWrite;
import com.botmaker.plugin.api.source.PluginValues;
import com.botmaker.plugin.api.source.RunParameter;
import com.botmaker.plugin.api.value.Expr;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.plugin.host.LoadedPlugin;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The host's side of {@link StudioServices} — the host capabilities a plugin's editor may reach.
 *
 * <p><b>Everything here already existed; none of it is new capability.</b> The paths are the open project's
 * {@link ProjectConfig}; the look and the choosers are a {@link UiPort}, which Studio fills ({@code FxUi}) and which
 * is {@link UiPort#NONE} with no user interface attached (2026-11-05), when {@link #hasUi()} says false. What the
 * class adds is the *shape* — a set of interfaces a plugin can compile against without seeing a Studio type, which is
 * the only way an editor written outside this repository can look and behave like one written inside it.
 *
 * <p><b>It fails soft, on purpose.</b> A plugin has no way to know whether a project is open, so a missing project
 * answers with the working directory rather than null.
 */
public final class HostServices implements StudioServices {

    /** The user interface attached now, which {@link #forProject(ProjectConfig)} hands out; none until one attaches. */
    private static volatile UiPort attached = UiPort.NONE;

    private final ProjectConfig project;
    /** Asked on every call, so services held for a whole project follow a UI that attaches or detaches meanwhile. */
    private final Supplier<UiPort> ui;
    /**
     * The plugin set current when a project's services were made (2026-11-29, phase 0b): what a plugin asks through
     * them answers for that project's set, whichever thread asks. Null with no project: the current set answers.
     */
    private final PluginSet set;

    public HostServices(ProjectConfig project, UiPort ui) {
        this(project, () -> ui);
    }

    private HostServices(ProjectConfig project, Supplier<UiPort> ui) {
        this.project = project;
        this.ui = () -> Optional.ofNullable(ui.get()).orElse(UiPort.NONE);
        this.set = project == null ? null : PluginHost.current();
    }

    /** {@code work} answered for this project's set, or the current one with no project. */
    private <T> T inSet(Supplier<T> work) {
        return set == null ? work.get() : PluginHost.in(set, work);
    }

    /**
     * {@code target}, each of its calls made inside this project's set: what a plugin holds and calls later, from its
     * own thread, reads this project's grammar and values, not the shown one's. Itself with no project, or for a
     * {@code NONE}.
     */
    private <T> T bound(Class<T> type, T target, T none) {
        if (set == null || target == none) return target;
        return boundTo(set, type, target);
    }

    /** {@code target} as {@code type}, each call made inside {@code set}, throwing what the target threw. */
    @SuppressWarnings("unchecked")
    static <T> T boundTo(PluginSet set, Class<? super T> type, T target) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) return method.invoke(target, args);
            try {
                return PluginHost.in(set, () -> {
                    try {
                        return method.invoke(target, args);
                    } catch (InvocationTargetException e) {
                        throw new Thrown(e.getCause());
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                });
            } catch (Thrown thrown) {
                throw thrown.getCause();
            }
        };
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }

    /** What a call made in the set threw, carried out of it as it was. */
    private static final class Thrown extends RuntimeException {
        Thrown(Throwable cause) {
            super(cause);
        }
    }

    /** The plugin calling, found among this project's set. */
    private Optional<LoadedPlugin> calling() {
        return inSet(PluginHost::calling);
    }

    /** The services for the project {@code config} describes, its dialogs and look through {@code ui}. */
    public static HostServices forProject(ProjectConfig config, UiPort ui) {
        return new HostServices(config, ui);
    }

    /** The same, through whichever user interface is attached when a plugin asks ({@link #attach}), or none. */
    public static HostServices forProject(ProjectConfig config) {
        return new HostServices(config, () -> attached);
    }

    /** Makes {@code ui} the one {@link #forProject(ProjectConfig)} hands out; null detaches it. */
    public static void attach(UiPort ui) {
        attached = ui == null ? UiPort.NONE : ui;
    }

    @Override
    public Path projectDir() {
        return project == null ? Path.of("") : project.projectPath();
    }

    /**
     * The calling plugin's own folder of the resources, {@code plugins/<group>/<artifact>/} ({@link PluginOwners#folder},
     * 2026-10-30): two plugins writing {@code images/} at the root wrote over each other's files. One instance serves
     * every plugin, so the plugin is the one calling ({@link PluginHost#calling}); a call of the host's own answers
     * the resources' root.
     */
    @Override
    public Path resourcesDir() {
        if (project == null) return Path.of("");
        Path root = project.resourcesRoot();
        return calling().map(plugin -> PluginOwners.folder(root, plugin.coordinate())).orElse(root);
    }

    /**
     * The calling plugin's state folder of the open bot ({@link PluginOwners#stateFolder}), created here; empty between
     * projects, for a call of the host's own, or when the folder cannot be made.
     */
    @Override
    public Optional<Path> stateDir() {
        if (project == null) return Optional.empty();
        return calling().flatMap(plugin -> {
            Path dir = PluginOwners.stateFolder(project.projectPath(), plugin.coordinate());
            try {
                return Optional.of(Files.createDirectories(dir));
            } catch (IOException e) {
                return Optional.empty();
            }
        });
    }

    /** Whether the {@link UiPort} these services were made with shows anything: false for {@link UiPort#NONE}. */
    @Override
    public boolean hasUi() {
        return ui.get().present();
    }

    @Override
    public Theme theme() {
        return ui.get().theme();
    }

    @Override
    public Dialogs dialogs() {
        return ui.get().dialogs();
    }

    /**
     * The open project's bot, or {@link Runs#NONE} between projects.
     *
     * <p>Read from {@link HostRuns} rather than held, and that is the one thing about it worth knowing: this
     * class is built ad hoc from a {@code ProjectConfig} at several call sites with no event bus in scope, and
     * an instance can outlive the project it was made for. Asking the live channel each time is what stops a
     * plugin's editor, built for a project the user has since left, from starting that project's bot.
     */
    @Override
    public Runs runs() {
        return bound(Runs.class, inSet(HostRuns::live), Runs.NONE);
    }

    /** The runner {@link #serveSideRuns} installed: {@code run.SideRunner} in the core and in Studio, else none. */
    private static volatile SideRuns sideRuns = SideRuns.NONE;

    /**
     * Makes {@code runner} what every plugin's {@link #sideRuns()} starts through, with or without a bot open; null
     * takes it away. Installed by each process's start: this package does not name {@code run}, which imports it.
     */
    public static void serveSideRuns(SideRuns runner) {
        sideRuns = runner == null ? SideRuns.NONE : runner;
    }

    /** A bot that is not the open one, run beside it: the same runner with or without a project. */
    @Override
    public SideRuns sideRuns() {
        // The side run's views are lent by this project, whichever thread starts it (plan phase 1, 2026-11-29).
        return bound(SideRuns.class, sideRuns, SideRuns.NONE);
    }

    /** The calls {@link #serveCalls} installed: {@code calls.HostCalls} in the core and in Studio, else none. */
    private static volatile BotCalls calls = BotCalls.NONE;

    /**
     * Makes {@code runner} what every plugin's {@link #calls()} starts through, with or without a bot open; null takes
     * it away. Installed by each process's start, for the reason {@link #serveSideRuns} is.
     */
    public static void serveCalls(BotCalls runner) {
        calls = runner == null ? BotCalls.NONE : runner;
    }

    /** A plugin's call of a bot its pom links. */
    @Override
    public BotCalls calls() {
        // The calls find the calling plugin's pom among this project's set, whichever thread starts one.
        return bound(BotCalls.class, calls, BotCalls.NONE);
    }

    /** The registry {@link #serveLiveRuns} installed: {@code run.claims.RegistryHolds} in the core and in Studio. */
    private static volatile LiveRuns liveRuns = LiveRuns.NONE;

    /**
     * Makes {@code holds} what every plugin's {@link #liveRuns()} holds through, with or without a bot open; null takes
     * it away. Installed by each process's start, for the reason {@link #serveSideRuns} is.
     */
    public static void serveLiveRuns(LiveRuns holds) {
        liveRuns = holds == null ? LiveRuns.NONE : holds;
    }

    /** This PC's live runs, for setup work that holds what a run could be dealt. */
    @Override
    public LiveRuns liveRuns() {
        // A hold reads this project's pools and grammar, whichever thread holds (plan phase 1, 2026-11-29).
        // Asked with this project's services: what a pool says a holder of its value locks reads its settings.
        LiveRuns served = liveRuns instanceof ProjectLiveRuns holds ? holds.servedBy(this) : liveRuns;
        return bound(LiveRuns.class, served, LiveRuns.NONE);
    }

    /**
     * The open project's managed values, or {@link PluginValues#NONE}
     * between projects.
     *
     * <p>Read from {@link HostPluginValues} rather than held, for the reason {@link #runs()} is: this class
     * is built ad hoc from a {@code ProjectConfig} and an instance can outlive the project it was made for,
     * so asking the live channel each time is what stops a plugin's window writing into a file the user has
     * left behind.
     */
    @Override
    public PluginValues pluginValues() {
        return bound(PluginValues.class, inSet(HostPluginValues::live), PluginValues.NONE);
    }

    /**
     * The calling plugin's values of this PC, served by the newest version of it this process bound
     * ({@link HostFolders}), whether or not a project is open; {@link PluginValues#NONE} for a call of the host's own.
     */
    @Override
    public PluginValues hostValues() {
        // Each call made in this project's set, so a read uses its grammar, the calling plugin's own classes.
        return bound(PluginValues.class, calling().map(HostFolders::of).orElse(PluginValues.NONE), PluginValues.NONE);
    }

    /** The open bot's constants of {@code type}, each an expression naming it; none between projects. */
    @Override
    public <T> List<Expr<T>> constants(Class<T> type) {
        return inSet(() -> HostPluginValues.installed().map(values -> values.constantsOf(type)).orElse(List.of()));
    }

    /** The open bot's parameters and facts of {@code type}, each an expression naming it; none between projects. */
    @Override
    public <T> List<Expr<T>> parameters(Class<T> type) {
        return inSet(() -> HostPluginValues.installed().map(values -> values.parametersOf(type)).orElse(List.of()));
    }

    /** The open bot's constant {@code member} of {@code set}, an expression naming it; empty between projects. */
    @Override
    public <T> Optional<Expr<T>> constant(Class<T> type, ManagedValue<?> set, PluginValues.Member member) {
        return inSet(() -> HostPluginValues.installed().flatMap(values -> values.constantOf(type, set, member)));
    }

    /** The open bot's parameter {@code parameter} names, an expression naming it; empty between projects. */
    @Override
    public <T> Optional<Expr<T>> parameter(Class<T> type, RunParameter parameter) {
        return inSet(() -> HostPluginValues.installed().flatMap(values -> values.parameterOf(type, parameter)));
    }

    /** The parameter {@code written} added, an expression naming it; empty between projects. */
    @Override
    public <T> Optional<Expr<T>> parameter(Class<T> type, ParameterWrite written) {
        return inSet(() -> HostPluginValues.installed().flatMap(values -> values.parameterOf(type, written)));
    }

    /** The accessor of {@code record}'s {@code component} in {@code set}; empty between projects. */
    @Override
    public <F> Optional<Expr<F>> component(Class<F> type, ManagedValue<?> set, PluginValues.RecordOf record,
                                           PluginValues.Component component) {
        return inSet(() -> HostPluginValues.installed()
                .flatMap(values -> values.componentOf(type, set, record, component)));
    }

    /** The open bot's method {@code typed} names, a method reference of {@code type}; empty between projects. */
    @Override
    public <F> Optional<Expr<F>> reference(Class<F> type, String typed) {
        return inSet(() -> HostPluginValues.installed().flatMap(values -> values.referenceOf(type, typed)));
    }

    /**
     * The open project's undo history, or {@link History#NONE} between projects — read from {@link HostHistory}
     * each time, for the reason {@link #runs()} is.
     */
    @Override
    public History history() {
        return bound(History.class, inSet(HostHistory::live), History.NONE);
    }

    /** The undo of the calling plugin's values of this PC ({@link HostFolders}); never a step of {@link #history()}. */
    @Override
    public History hostHistory() {
        return calling().map(HostFolders::historyOf).orElse(History.NONE);
    }

    @Override
    public void status(String message) {
        inSet(() -> {
            HostRuns.status(message);
            return null;
        });
    }

    /** Each line attributed to the plugin whose class wrote it ({@link PluginLogs}), shown in the Plugins window. */
    @Override
    public PluginLog log() {
        if (set == null) return PluginLogs.CALLER;
        // Kept in this project's set, whichever thread writes.
        return new PluginLog() {
            @Override
            public void info(String message) {
                PluginHost.in(set, () -> PluginLogs.CALLER.info(message));
            }

            @Override
            public void warn(String message) {
                PluginHost.in(set, () -> PluginLogs.CALLER.warn(message));
            }

            @Override
            public void error(String message, Throwable cause) {
                PluginHost.in(set, () -> PluginLogs.CALLER.error(message, cause));
            }
        };
    }

    /**
     * The calling plugin's run {@code entry} started again on its rebuilt jar ({@link DevReloads}): the open project's,
     * read at the call for the reason {@link #runs()} is; refused between projects and in a process that serves none.
     */
    @Override
    public DevReload devReload(RunEntry entry) {
        return inSet(() -> DevReloads.reload(PluginHost.calling(), entry));
    }

    // CaptureAdapter stood here from the day this class was written until 2026-08-31, implementing the
    // contract's Capture: selectRegion, pickPoint, sampleColor, grabFrame and toFxImage, over Studio's own
    // ScreenCaptureService. All of it is gone with that interface.
    //
    // Two deletions in one, and they are separate arguments. grabFrame answered "one frame of what the host
    // looks at" out of a default capture target — capture-target vocabulary written so as not to say the
    // word — and the host holds no targets any more. The other four went because the maintainer's ruling is
    // that the overlay and the desktop grab do not belong to the editor either: putting a full-screen surface
    // over a running game and asking the user to point at something in it is about what a bot sees from end
    // to end. So the overlay itself moved to the SDK plugin with them, and the toolkit's screen-pick widgets
    // take theirs from a ScreenPicks the plugin registers.
    //
    // grabTargetFrame, sampleFromTarget, chooseSource and defaultSource were implemented here from phase 12a
    // until 2026-08-27 and went the same way, for the reason recorded on StudioServices: what they described
    // was the SDK's own vocabulary, which no second plugin could have contributed.
    //
    // The theme and the dialogs were implemented here until 2026-11-05; they are Studio's FxUi now, behind the
    // core's UiPort, so this class names no JavaFX type.
}

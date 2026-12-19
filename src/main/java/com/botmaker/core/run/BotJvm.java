// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.StudioProjectSettings;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.services.MavenService;
import com.botmaker.runlog.RunLog;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.agent.TracePlan;
import com.botmaker.plugin.api.catalog.MemberId;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The options every JVM Studio starts a bot in takes, in one place because there are two such JVMs — the
 * run ({@link CodeExecutionService}) and the debug ({@link DebuggingService}) — and a bot that
 * warns under one and not the other is a difference nobody intended.
 *
 * <p>These are not Studio's own options: Studio's are in {@code pom.xml} (the {@code javafx:run} plugin and
 * jpackage) and in its jar manifest. A bot runs in a JVM of its own, launched from Java, so its command
 * line is built here.
 */
public final class BotJvm {

    /**
     * <b>{@code --enable-native-access=ALL-UNNAMED}</b>: the SDK loads OpenCV's natives through
     * {@code System.loadLibrary} from the classpath (an unnamed module), which JDK 24 warns about by name
     * and a later release will refuse outright. The bot did nothing wrong and the warning is the first
     * thing its author sees in the output pane, so it is granted rather than explained.
     */
    public static final List<String> OPTIONS = List.of("--enable-native-access=ALL-UNNAMED");

    /**
     * {@link #OPTIONS}, then {@code -D<name>=<value>} for each of this checkout's run properties
     * ({@code StudioProjectSettings.runProperties}, set by a plugin through {@code Runs.setProperty}) — what this
     * machine starts the bot with, such as the SDK's {@code botmaker.launch.target} (2026-09-27). One argument
     * per property, so a value with spaces reaches the bot whole; a blank name is skipped.
     */
    public static List<String> options(StudioProjectSettings settings) {
        return options(settings == null ? Map.of() : settings.runProperties());
    }

    /**
     * {@code -javaagent:<jar>=<plan>}: the run agent ({@code run.agent}, one since 2026-11-03), the host in the
     * bot's JVM. It keeps the run's log under {@code <project>/target/botmaker-runs}, hands each plugin declared on
     * the bot's classpath its run channel, and traces each call the bot's own classes
     * ({@code config.compiledOutputPath()}) make into an offered class of the project's plugins, minus what the
     * Trace tab hides ({@code hiddenTraceWriters}). The plan is a file beside the classes, rewritten every run.
     * Empty only when the agent cannot be written: a run never fails over it.
     */
    public static List<String> runAgent(ProjectConfig config, StudioProjectSettings settings) {
        return runAgent(config, settings, Optional.empty(), Optional.empty());
    }

    /**
     * {@link #runAgent} for a run live in the registry as {@code held} (a side run, spec
     * {@code 2026-11-26-run-places-design.md} §5): its claims are checked against every other run's. Empty
     * {@code held}: granted, as before.
     */
    public static List<String> runAgent(ProjectConfig config, StudioProjectSettings settings,
                                        Optional<HeldRun> held) {
        return runAgent(config, settings, Optional.empty(), held);
    }

    /**
     * {@link #runAgent} for a run whose plugins keep their values of this PC (2026-11-15): the caller readies the
     * folders before it ({@code HostFolders.readyForRun}) and commits what it wrote after ({@code afterRun}). A try,
     * a debug session and a side run keep none. {@code held}: as {@link #runAgent(ProjectConfig,
     * StudioProjectSettings, Optional)}.
     */
    public static List<String> keepingRunAgent(ProjectConfig config, StudioProjectSettings settings,
                                               Optional<HeldRun> held) {
        return runAgent(config, settings, Optional.of(HostFolders.root()), held);
    }

    /** {@link #runAgent(ProjectConfig, StudioProjectSettings, Optional)} for a side run on {@code classes}, a base. */
    public static List<String> sideAgent(ProjectConfig config, Path classes, Optional<HeldRun> held) {
        return runAgent(config, null, classes, Optional.empty(), held);
    }

    private static List<String> runAgent(ProjectConfig config, StudioProjectSettings settings,
                                         Optional<Path> hostValues, Optional<HeldRun> held) {
        if (config == null) return List.of();
        return runAgent(config, settings, config.compiledOutputPath(), hostValues, held);
    }

    private static List<String> runAgent(ProjectConfig config, StudioProjectSettings settings, Path classes,
                                         Optional<Path> hostValues, Optional<HeldRun> held) {
        try {
            // A held run's plan is its own: two side runs started together would each read the other's run id.
            Path plan = held.map(run -> run.forgetsAtEnd(runPlan(config, run.runId()))).orElseGet(() -> runPlan(config));
            return agent(config, settings, classes, plan, false, held.map(HeldRun::runId),
                    held.map(HeldRun::registry), hostValues);
        } catch (IOException | RuntimeException e) {
            System.err.println("Runs this time without its log and call trace: " + e.getMessage());
            return List.of();
        }
    }

    /**
     * {@link #runAgent} for one of several runs (spec {@code 2026-11-15-run-claims-design.md} §5): its plan, a file of
     * its own beside the classes, names the live runs its claims are checked in. Unlike one run's, it throws when the
     * agent cannot be written: a run of several without it would take claims unchecked.
     *
     * @return the agent's argument, and the plan file, which the run reads once at its start
     */
    public static Agent pooledAgent(ProjectConfig config, StudioProjectSettings settings, String runId, Path registry)
            throws IOException {
        Path plan = runPlan(config, runId);
        List<String> argument = agent(config, settings, config.compiledOutputPath(), plan, true, Optional.of(runId),
                Optional.of(registry), Optional.of(HostFolders.root()));
        return new Agent(argument, plan);
    }

    /**
     * {@link #pooledAgent} for a run of a bot that is not open (plan {@code 2026-11-29-run-page-and-open-bots.md}
     * phase 3): its classes are {@code classes}, a compile for calls.
     */
    public static Agent homeAgent(ProjectConfig config, Path classes, String runId, Path registry) throws IOException {
        Path plan = runPlan(config, runId);
        List<String> argument = agent(config, null, classes, plan, true, Optional.of(runId), Optional.of(registry),
                Optional.of(HostFolders.root()));
        return new Agent(argument, plan);
    }

    /** The agent's command-line argument and the plan file it names. */
    public record Agent(List<String> arguments, Path plan) {

        public Agent {
            arguments = List.copyOf(arguments);
        }
    }

    /**
     * {@link #runAgent} for a call (spec {@code 2026-11-29-bot-contract-design.md} §5.5): the called bot's classes are
     * {@code classes}, its own compile, not {@code target/classes}. Held as {@code held}, it throws when the agent cannot
     * be written: a call without it would take claims unchecked.
     */
    public static List<String> callAgent(ProjectConfig config, Path classes, HeldRun held) throws IOException {
        Path plan = held.forgetsAtEnd(runPlan(config, held.runId()));
        return agent(config, null, classes, plan, false, Optional.of(held.runId()), Optional.of(held.registry()),
                Optional.empty());
    }

    /**
     * The agent's arguments over {@code classes}, then {@code -Dbotmaker.bot=<groupId:artifactId>}, the bot's own
     * coordinate, which owns its parameters' keys ({@link ParamKey#of}); left out when the pom names none.
     */
    private static List<String> agent(ProjectConfig config, StudioProjectSettings settings, Path classes, Path plan,
                                      boolean several, Optional<String> runId, Optional<Path> registry,
                                      Optional<Path> hostValues) throws IOException {
        List<String> offered = PluginHost.menuFacades().stream().map(f -> f.type().getName()).toList();
        RunAgentJar.Jars jars = RunAgentJar.jars();
        PluginHost.TraceMarks marks = PluginHost.traceMarks();
        TracePlan trace = new TracePlan(Set.of(classes), Set.copyOf(offered),
                settings == null ? Set.of() : Set.copyOf(settings.hiddenTraceWriters()),
                keys(marks.untraced()), keys(marks.readsScreen()));
        new RunPlan(trace, Optional.of(config.projectPath().resolve(RunLog.FOLDER)), jars.inner(), runId, registry,
                hostValues, several, runId.isPresent() ? parameters(config) : List.of()).write(plan);
        List<String> out = new ArrayList<>();
        out.add("-javaagent:" + jars.agent() + "=" + plan);
        MavenService.readIdentity(config.projectPath())
                .ifPresent(bot -> out.add("-D" + ParamKey.BOT_PROPERTY + "=" + bot));
        return List.copyOf(out);
    }

    /** Where {@link #runAgent} writes the plan the agent reads once, at the JVM's start. */
    static Path runPlan(ProjectConfig config) {
        return config.compiledOutputPath().resolveSibling("botmaker-run.properties");
    }

    /** {@code members} as the trace plan names a method ({@link TracePlan#key}). */
    private static Set<String> keys(Set<MemberId> members) {
        return members.stream().map(m -> TracePlan.key(m.declaringClass(), m.name(), m.descriptor()))
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * The bot's parameters in declaration order, each as a pool's hold names it ({@code <group>#<method>}), read from
     * its sources: the agent finds the run's identity among them ({@link RunPlan#parameters}). None when they cannot be
     * read: such a run rests no identity, and says so.
     */
    private static List<String> parameters(ProjectConfig config) {
        try {
            return BotMarks.declared(config, null, PluginHost.plugins()).parameters().stream()
                    .map(each -> each.group().canonical() + "#" + each.name()).toList();
        } catch (RuntimeException unread) {
            return List.of();
        }
    }

    /** The plan of the run {@code runId} holds in the live runs, a file of its own. */
    private static Path runPlan(ProjectConfig config, String runId) {
        return config.compiledOutputPath().resolveSibling("botmaker-run-" + runId + ".properties");
    }

    static List<String> options(Map<String, String> runProperties) {
        List<String> out = new ArrayList<>(OPTIONS);
        if (runProperties != null) {
            runProperties.forEach((name, value) -> {
                if (name != null && !name.isBlank() && value != null) out.add("-D" + name.trim() + "=" + value);
            });
        }
        return List.copyOf(out);
    }

    private BotJvm() {
    }
}

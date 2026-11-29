// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.params.JavaParameters;
import com.botmaker.core.run.SideRunner;
import com.botmaker.core.run.agent.RunPlan;
import com.botmaker.core.run.claims.ClaimCalls;
import com.botmaker.core.run.claims.PoolSources;
import com.botmaker.core.run.claims.PooledRuns;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.runtime.JavacRelease;
import com.botmaker.core.util.ClassPathManager;
import com.botmaker.java.grammar.ParamsFitter;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.parse.JavaLevel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Runs of a bot that is not open (plan {@code 2026-11-29-run-page-and-open-bots.md} phase 3): Home's run page and
 * {@code run_bot} naming such a bot start them without opening it. Each is built as a called bot is
 * ({@link SideRunner#buildForCall}, so {@code target/classes} and {@code params/} stay as they are), runs on its
 * runner's values (its {@code params/}, the agent rewriting each), and is dealt by the bot's own pools as several runs
 * of an open bot are. A plugin's pools are not dealt: its plugins are not loaded for a bot that is not open.
 *
 * <p>Each run lives in its own process, held in the run registry as a run of the bot's folder, its output in its
 * {@link SeveralRuns#log}; this core's end ends them.
 */
public final class HomeRuns {

    private final SideRunner.Libraries libraries;
    private final RunRegistry registry;

    /** Runs whose libraries {@code libraries} resolves, held in {@code registry}. */
    public HomeRuns(SideRunner.Libraries libraries, RunRegistry registry) {
        this.libraries = libraries;
        this.registry = registry;
    }

    /** Runs as this PC builds and holds them. */
    public static HomeRuns ofThisPc() {
        return new HomeRuns(SideRunner.Libraries.MAVEN, RunRegistry.ofThisPc());
    }

    /** Where the runs are held. */
    public RunRegistry registry() {
        return registry;
    }

    /**
     * Builds {@code bot} and starts the runs {@code ask} asks for, or only counts them; what started is told by its
     * {@link CoreEvent.RunsStarted}, named {@code token}.
     *
     * @throws PooledRuns.Refused when the folder holds no bot, it does not compile (its first error said), its pools
     *                            no longer fit it, or its values cannot be read; a start that started none is told
     */
    public CoreEvent.RunsStarted start(Path bot, SeveralAsk ask, String token) throws PooledRuns.Refused {
        Path dir = bot.toAbsolutePath().normalize();
        String name = dir.getFileName().toString();
        SideRunner.CallBuild build;
        try {
            build = SideRunner.buildForCall(dir, libraries);
        } catch (IOException e) {
            String message = String.valueOf(e.getMessage());
            String compile = "The bot does not compile: ";
            throw new PooledRuns.Refused(message.startsWith(compile)
                    ? name + " doesn't compile: " + message.substring(compile.length())
                    : name + " could not be built: " + message);
        }
        JavaLevel level = JavacRelease.level(dir);
        List<RunPlan.Pooled> own;
        try {
            own = CallValues.own(level, build);
        } catch (IOException e) {
            throw new PooledRuns.Refused(name + "'s values could not be read: " + e.getMessage());
        }
        PoolSources.Read read = pools(build, level);
        Optional<String> unfit = PooledRuns.unfit(build.classes(), read);
        if (unfit.isPresent()) throw new PooledRuns.Refused(unfit.get());
        if (ask.how() != SeveralAsk.How.COUNT) {
            for (String said : HostFolders.readyForRun()) System.err.println("[BotMaker] " + said);
        }
        PooledRuns.Outcome outcome = PooledRuns.start(SeveralRuns.bot(dir), dir, read, ask, registry,
                (runId, pooled) -> SideRunner.startHome(build, runId, merged(own, pooled), registry.folder(),
                        () -> {
                            for (String said : HostFolders.afterRun("Run " + runId + " of " + name)) {
                                System.err.println("[BotMaker] " + said);
                            }
                        }));
        try {
            outcome = outcome.claiming(ClaimCalls.in(build.classes()));
        } catch (RuntimeException e) {
            // Only words: each run's claims are checked as it makes them.
        }
        List<CoreEvent.RunsStarted.Started> runs = outcome.listed().stream()
                .map(row -> new CoreEvent.RunsStarted.Started(row.row() + 1, row.runId(), row.picks(), row.notes()))
                .toList();
        return new CoreEvent.RunsStarted(token, outcome.words(), runs, outcome.warnings(), outcome.offers(),
                ask.how() == SeveralAsk.How.COUNT);
    }

    /**
     * Stops every live run of {@code bot}, however it was started, but one this core holds until its process starts.
     *
     * @return how many were asked to end
     */
    public int stopAll(Path bot) {
        int stopped = 0;
        for (RunRegistry.LiveRun run : SeveralRuns.of(registry, bot)) if (SeveralRuns.stop(run)) stopped++;
        return stopped;
    }

    /** The runner's values with what the run was dealt: a pooled method takes the dealt value. */
    static List<RunPlan.Pooled> merged(List<RunPlan.Pooled> own, List<RunPlan.Pooled> dealt) {
        Map<String, RunPlan.Pooled> byMethod = new LinkedHashMap<>();
        for (RunPlan.Pooled value : own) byMethod.put(value.owner() + "#" + value.method(), value);
        for (RunPlan.Pooled value : dealt) byMethod.put(value.owner() + "#" + value.method(), value);
        return List.copyOf(byMethod.values());
    }

    /**
     * The bot's own pools, read from its sources as the runner has them: its {@code params/}, or, never opened, its
     * starting copies.
     */
    private static PoolSources.Read pools(SideRunner.CallBuild build, JavaLevel level) {
        ProjectConfig config = build.config();
        Map<Path, String> sources = new LinkedHashMap<>();
        List<String> files = new ArrayList<>(ClassPathManager.findJavaFiles(config.sourceRoot()));
        Path starting = config.projectPath().resolve(ParamsFitter.STARTING);
        if (!Files.isDirectory(config.parametersPackageDir()) && Files.isDirectory(starting)) {
            files.addAll(ClassPathManager.findJavaFiles(starting));
        }
        for (String file : files) {
            try {
                sources.put(Path.of(file), Files.readString(Path.of(file)));
            } catch (IOException unreadable) {
                // A file that cannot be read declares no pool.
            }
        }
        // JDT refuses an entry that is not there (a bot with no resources folder).
        List<String> classpath = build.classpath().stream().filter(entry -> Files.exists(Path.of(entry))).toList();
        BotIndex index = BotIndex.over(level, sources, classpath, config.sourceRoot());
        return PoolSources.ofBot(SeveralRuns.bot(config.projectPath()),
                JavaParameters.pools(index, PluginHost.grammar()));
    }
}

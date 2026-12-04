// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.run.RunTelemetry;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.run.variant.RunVariants;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.plugin.api.run.BotCalls;
import com.botmaker.plugin.api.run.CallHandle;
import com.botmaker.plugin.host.LoadedPlugin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The host's {@link BotCalls} (plan {@code 2026-11-29-bot-calls-local.md} phase 8): a plugin's call of a bot its own
 * pom links, run as a bot's call is ({@link CallRunner}) but with no caller run: the values are the plugin's, by
 * parameter name, checked against the called bot's compiled {@code params/bot/} groups; the claims are the keys it
 * names, claimed for the call before it starts. {@link #start} compiles and starts it, and answers before it ends.
 *
 * <p>A plugin is a dev build when its links are {@code -SNAPSHOT} (a release refuses one), so a {@code -SNAPSHOT} link
 * runs the bot's folder whatever the open project's dev mode.
 */
public final class HostCalls implements BotCalls {

    private final Supplier<Optional<Path>> pluginJar;
    private final CalledBots.Places places;
    private final Variants.Libraries libraries;
    private final RunRegistry registry;

    /**
     * Calls of the plugin whose jar {@code pluginJar} gives at each start (the calling one), found in {@code places},
     * their libraries by {@code libraries}, held in {@code registry}.
     */
    public HostCalls(Supplier<Optional<Path>> pluginJar, CalledBots.Places places, Variants.Libraries libraries,
                     RunRegistry registry) {
        this.pluginJar = pluginJar;
        this.places = places;
        this.libraries = libraries;
        this.registry = registry;
    }

    /** The calling plugin's calls, as this PC finds and runs them. */
    public static HostCalls ofThisPc() {
        return new HostCalls(() -> PluginHost.calling().map(LoadedPlugin::jar), CalledBots.Places.ofThisPc(),
                Variants.Libraries.MAVEN, RunRegistry.ofThisPc());
    }

    @Override
    public CallHandle start(CalledBot bot, Map<String, Object> values, List<String> claims) throws IOException {
        Objects.requireNonNull(bot, "bot");
        Objects.requireNonNull(values, "values");
        Objects.requireNonNull(claims, "claims");
        for (Map.Entry<String, Object> each : values.entrySet()) {
            if (each.getKey() == null || each.getValue() == null) {
                throw new IOException("A call's value names a parameter and gives it a value: " + each);
            }
        }
        for (String key : claims) {
            if (key == null) throw new IOException("A call's claim is a key, not nothing");
        }
        Map<String, Object> given = Map.copyOf(values);
        List<String> keys = List.copyOf(claims);
        Path jar = pluginJar.get().orElseThrow(() -> new IOException("Only a plugin calls a bot this way."));
        List<CalledBots.Link> links = CalledBots.pluginLinks(jar);
        if (links.stream().noneMatch(link -> link.bot().equals(bot))) {
            throw new IOException(bot + " is not a bot this plugin links: its pom names none as a <type>bmk</type> "
                    + "dependency");
        }
        Path dir = CallRunner.folderIn(CalledBots.chainOf(jar, links, true, places), bot)
                .orElseThrow(() -> new IOException("BotMaker has no " + bot + " to run"));
        RunVariants.Start build;
        try {
            Variants.Base base = Variants.base(dir, libraries);
            build = RunVariants.start(base, RunVariants.Values.ofClosed(base.config()), List.of());
        } catch (IOException e) {
            String message = String.valueOf(e.getMessage());
            String compile = "The bot does not compile: ";
            throw new IOException(message.startsWith(compile)
                    ? bot.artifactId() + " doesn't compile: " + message.substring(compile.length())
                    : bot.artifactId() + " could not be built: " + message, e);
        }
        // TODO(params-variants phase 5): `given` becomes the called bot's variant; until then it runs on its compiled
        // values.
        HeldRun held = HeldRun.open(registry, SeveralRuns.bot(dir), "")
                .orElseThrow(() -> new IOException(bot.artifactId() + " could not be held with the runs"));
        AtomicReference<Process> live = new AtomicReference<>();
        AtomicBoolean stopped = new AtomicBoolean();
        CompletableFuture<CallResult> ended = new CompletableFuture<>();
        try {
            for (String key : keys) {
                if (!registry.claim(held.runId(), key)) throw new IOException(key + " is held by another run");
            }
            CallRunner itsCalls = new CallRunner(dir, () -> true, places, libraries, registry);
            Thread.ofPlatform().daemon().name("botmaker-call-" + bot.artifactId()).start(() -> {
                try (held) {
                    ended.complete(itsCalls.started(bot, dir, build, held, "", event -> { },
                            RunTelemetry.Listener.NONE, live, stopped));
                } catch (RuntimeException e) {
                    ended.complete(new CallResult.Failed(bot.artifactId() + " could not run: " + e));
                }
            });
        } catch (IOException | RuntimeException | Error e) {
            // Nothing runs it: its entry and claims go now, not when this process ends.
            held.close();
            throw e;
        }
        return new Handle(held.runId(), ended, live, stopped);
    }

    private record Handle(String runId, CompletableFuture<CallResult> end, AtomicReference<Process> live,
                          AtomicBoolean stopped) implements CallHandle {

        @Override
        public CompletionStage<CallResult> ended() {
            return end.minimalCompletionStage();
        }

        @Override
        public void stop() {
            if (end.isDone()) return;
            stopped.set(true);
            Process process = live.getAndSet(null);
            if (process != null && process.isAlive()) CallRunner.stop(process);
        }
    }
}

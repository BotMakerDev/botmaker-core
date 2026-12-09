// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.run.RunTelemetry;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralRuns;
import com.botmaker.core.run.variant.RunVariants;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.plugin.api.run.BotCalls;
import com.botmaker.plugin.api.run.CallHandle;
import com.botmaker.plugin.host.LoadedPlugin;
import com.botmaker.plugin.host.RunSpeller;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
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
        // The plugin's pom pins one version of each bot it links: that copy runs, whatever version was asked.
        CalledBot pinned = links.stream().map(CalledBots.Link::bot)
                .filter(linked -> linked.coordinate().equals(bot.coordinate())).findFirst()
                .orElseThrow(() -> new IOException(bot.coordinate() + " is not a bot this plugin links: its pom names"
                        + " none as a <type>bmk</type> dependency"));
        Path dir = CallTree.of(CalledBots.chainOf(jar, links, true, places)).node(pinned)
                .orElseThrow(() -> new IOException("BotMaker has no " + bot + " to run")).folder();
        Variants.Base base;
        try {
            base = Variants.base(dir, libraries);
        } catch (Variants.NotCompiled e) {
            throw new IOException(bot.artifactId() + " doesn't compile: " + e.firstError(), e);
        } catch (IOException e) {
            throw new IOException(bot.artifactId() + " could not be built: " + e.getMessage(), e);
        }
        // A plugin's call runs the bot as it runs alone: its own values, the plugin's over them; its calls are its tree.
        RunVariants.Values own = RunVariants.Values.ofClosed(base.config());
        RunVariants.Start build = RunVariants.called(base, own, List.of(),
                own.sets(bot.artifactId(), sets(bot, own, given)));
        CallRunner itsCalls = new CallRunner(dir, () -> true, places, libraries, registry).prepare();
        HeldRun held = HeldRun.open(registry, SeveralRuns.bot(dir), "")
                .orElseThrow(() -> new IOException(bot.artifactId() + " could not be held with the runs"));
        AtomicReference<Process> live = new AtomicReference<>();
        AtomicBoolean stopped = new AtomicBoolean();
        CompletableFuture<CallResult> ended = new CompletableFuture<>();
        try {
            for (String key : keys) {
                if (!registry.claim(held.runId(), key)) throw new IOException(key + " is held by another run");
            }
            Thread.ofPlatform().daemon().name("botmaker-call-" + bot.artifactId()).start(() -> {
                try (held) {
                    ended.complete(itsCalls.started(pinned, dir, build, held, "", event -> { },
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

    /**
     * The plugin's {@code values} as a call's sets, by key: each named by its method
     * ({@code name}) or its group's simple name and method ({@code Login.name}), its value written as Java.
     *
     * @throws IOException naming the parameter when the bot has none of that name, it is given twice, or its value is
     *                     of a type nothing writes
     */
    private static Map<ParamKey, String> sets(CalledBot bot, RunVariants.Values own, Map<String, Object> values)
            throws IOException {
        Map<ParamKey, String> out = new LinkedHashMap<>();
        RunSpeller speller = new RunSpeller();
        for (Map.Entry<String, Object> value : values.entrySet()) {
            String name = value.getKey();
            PluginName said = PluginName.of(name);
            List<ParamDeclaration> named = own.declared().parameters().stream().filter(said::names).toList();
            if (named.isEmpty()) throw new IOException(bot.artifactId() + " has no parameter " + name);
            if (named.size() > 1) {
                throw new IOException(bot.artifactId() + " has several parameters " + name + ": name one as Group."
                        + name);
            }
            ParamDeclaration parameter = named.getFirst();
            if (out.containsKey(parameter.key())) {
                throw new IOException(parameter.group().simpleName() + "." + parameter.name() + " of "
                        + bot.artifactId() + " is given twice");
            }
            if (value.getValue() == null) throw new IOException(name + " of " + bot.artifactId() + " is given no value");
            String java = speller.java(value.getValue()).orElseThrow(() -> new IOException(name + " of "
                    + bot.artifactId() + " is given a " + value.getValue().getClass().getName()
                    + ", which BotMaker cannot write"));
            out.put(parameter.key(), java);
        }
        return out;
    }

    /**
     * How a plugin names a parameter of the bot it calls, read once at the contract's edge ({@code BotCalls} carries
     * JDK types only): {@code name}, or {@code Group.name} when two groups share it.
     *
     * @param group  the group's simple name; empty when the plugin gave the method only
     * @param method the method's name
     */
    private record PluginName(Optional<String> group, String method) {

        static PluginName of(String said) {
            int dot = said.indexOf('.');
            return dot < 0 ? new PluginName(Optional.empty(), said)
                    : new PluginName(Optional.of(said.substring(0, dot)), said.substring(dot + 1));
        }

        boolean names(ParamDeclaration parameter) {
            return parameter.name().equals(method)
                    && group.map(simple -> simple.equals(parameter.group().simpleName())).orElse(true);
        }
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

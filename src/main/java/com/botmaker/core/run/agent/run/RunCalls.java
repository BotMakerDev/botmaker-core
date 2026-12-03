// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent.run;

import com.botmaker.bot.calls.CallResult;
import com.botmaker.bot.calls.CalledBot;
import com.botmaker.bot.calls.Calls;
import com.botmaker.bot.params.ParamsMemory;
import com.botmaker.shared.ipc.TelemetryClient;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;

/**
 * The {@link Calls} of a run the core started (spec {@code 2026-11-29-bot-contract-design.md} §5.5): a call goes to
 * the core as a {@link CallAsk#KIND} ask on the run's channel, carrying what this run set of the called bot's
 * parameters, typed, and waits for the core's answer. The rest of the caller's values the core reads itself, off the
 * caller's {@code params/} by the grammar: no group of a called bot is ever run in the caller.
 */
final class RunCalls implements Calls.Service {

    private final TelemetryClient client;

    private RunCalls(TelemetryClient client) {
        this.client = client;
    }

    /**
     * Serves this run's calls over {@code client}. Here, not in {@link AgentRun}: a bot without bot-api on its class
     * path (an older one) loads nothing of it, and goes on with no calls.
     */
    static void serve(TelemetryClient client) {
        try {
            Calls.serve(new RunCalls(client));
        } catch (LinkageError older) {
            // No bot-api, or one without calls: the bot calls nothing.
        }
    }

    @Override
    public CallResult run(CalledBot bot, List<Method> with) {
        CallAsk ask = new CallAsk(bot.coordinate(), values(bot));
        try {
            String answer = client.ask(CallAsk.KIND, ask.json(), List.of(), -1).get();
            return answer == null ? new CallResult.Stopped() : CallAsk.Answer.read(answer).result();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CallResult.Stopped();
        } catch (ExecutionException e) {
            return new CallResult.Failed("the call of " + bot + " lost BotMaker: " + e.getCause().getMessage());
        }
    }

    /** What this run set or forgot of {@code bot}'s parameters: its copy's groups, in {@code params.<g>.<a>}. */
    static List<CallAsk.Value> values(CalledBot bot) {
        String folder = "." + part(bot.groupId()) + "." + part(bot.artifactId());
        List<CallAsk.Value> out = new ArrayList<>();
        for (Map.Entry<Method, Object> set : ParamsMemory.setValues().entrySet()) {
            if (!ofFolder(set.getKey(), folder)) continue;
            CallAsk.Value.of(set.getKey(), set.getValue()).ifPresentOrElse(out::add, () -> System.err.println(
                    "[BotMaker] " + set.getKey().getName() + " goes to " + bot + " at its value in params/: its type"
                            + " does not cross a call"));
        }
        for (Method forgot : ParamsMemory.forgotten()) if (ofFolder(forgot, folder)) out.add(CallAsk.Value.starting(forgot));
        return out;
    }

    private static boolean ofFolder(Method parameter, String folder) {
        return parameter.getDeclaringClass().getPackageName().endsWith(".params" + folder);
    }

    /** A coordinate's part as a package name: {@code PluginState.part}'s rule, which this half cannot load. */
    static String part(String text) {
        StringBuilder out = new StringBuilder();
        for (char c : text.toLowerCase(Locale.ROOT).toCharArray()) {
            out.append(Character.isJavaIdentifierPart(c) && c != '$' ? c : '_');
        }
        if (!out.isEmpty() && Character.isDigit(out.charAt(0))) out.insert(0, '_');
        return out.toString();
    }
}

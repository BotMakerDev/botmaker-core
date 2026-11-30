// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What each MCP session works on (plan 2026-11-30 core coexistence): the bots it opened, which it holds while it is
 * seen, and its current one, where its calls naming none go, whatever Studio shows. A call with no session
 * ({@code null}) holds nothing. Thread-safe.
 */
final class McpSessions {

    /** How long after its last request a session still holds its bots: the cli's bridge pings every 2 s. */
    static final Duration LIVE = Duration.ofSeconds(30);

    private static final class Session {
        private final Set<Path> held = new LinkedHashSet<>();
        private Path current;
        private Instant seen;
    }

    private final Clock clock;
    /** In the order sessions were first met. Guarded by this. */
    private final Map<String, Session> sessions = new HashMap<>();

    McpSessions(Clock clock) {
        this.clock = clock;
    }

    /** A request of {@code session} arrived. */
    synchronized void seen(String session) {
        if (session == null) return;
        Session known = sessions.get(session);
        if (known != null) known.seen = clock.instant();
    }

    /** {@code session} is gone, by its DELETE. */
    synchronized void ended(String session) {
        sessions.remove(session);
    }

    /** {@code session} opened {@code bot}: it holds it, and works on it now. */
    synchronized void opened(String session, Path bot) {
        if (session == null) return;
        Session known = sessions.computeIfAbsent(session, any -> new Session());
        known.held.add(bot);
        known.current = bot;
        known.seen = clock.instant();
    }

    /** {@code session} closed {@code bot} itself: it holds it no more, and follows Studio again if it was on it. */
    synchronized void released(String session, Path bot) {
        Session known = sessions.get(session);
        if (known == null) return;
        known.held.remove(bot);
        if (bot.equals(known.current)) known.current = null;
    }

    /** {@code session} asked Studio to show a bot: its calls naming none follow Studio from now on. */
    synchronized void follow(String session) {
        Session known = sessions.get(session);
        if (known != null) known.current = null;
    }

    /** {@code bot} closed: nobody holds it, and a session on it stays on it, so its next call says it closed. */
    synchronized void closed(Path bot) {
        sessions.values().forEach(each -> each.held.remove(bot));
    }

    /** The bot {@code session} works on, open or not; empty when it follows Studio. */
    synchronized Optional<Path> current(String session) {
        Session known = sessions.get(session);
        return known == null ? Optional.empty() : Optional.ofNullable(known.current);
    }

    /** The bots a session other than {@code caller}, seen within {@link #LIVE}, holds. */
    synchronized List<Path> heldByOthers(String caller) {
        Instant oldest = clock.instant().minus(LIVE);
        return sessions.entrySet().stream()
                .filter(each -> !each.getKey().equals(caller) && !each.getValue().seen.isBefore(oldest))
                .flatMap(each -> each.getValue().held.stream())
                .distinct().sorted().toList();
    }
}

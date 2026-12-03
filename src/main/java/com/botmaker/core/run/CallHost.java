// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.agent.run.CallAsk;
import com.botmaker.core.run.claims.HeldRun;
import com.botmaker.shared.ipc.TelemetryEvent;

import java.util.Optional;
import java.util.function.Consumer;

/**
 * Who runs the calls a run asks for (spec {@code 2026-11-29-bot-contract-design.md} §5.5): its telemetry hands each
 * {@link CallAsk#KIND} ask here, on a thread of its own, and answers the run with what it returns. Blocking: it returns
 * when the called run has ended.
 */
@FunctionalInterface
public interface CallHost {

    /** A run whose calls nobody serves: each fails, saying so. */
    CallHost NONE = (ask, caller, card, events) -> new CallAsk.Answer("failed",
            "calls are served only in a run of the open bot or of a bot it calls");

    /**
     * Runs the call {@code ask} carries ({@link CallAsk#json}) for the run {@code caller} is held as.
     *
     * @param card   shows how the call goes on the caller's card, as its own plugin's status
     * @param events what the caller's clients hear, for what the called run tells
     */
    CallAsk.Answer call(String ask, Optional<HeldRun> caller, Consumer<TelemetryEvent.Status> card,
                        Consumer<CoreEvent> events);

    /**
     * {@link #call(String, Optional, Consumer, Consumer)} whose called run's lines go to {@code trace}, the caller's
     * own console (2026-12-03); a host that shows none drops them.
     */
    default CallAsk.Answer call(String ask, Optional<HeldRun> caller, Consumer<TelemetryEvent.Status> card,
                                Consumer<CoreEvent> events, RunTelemetry.Listener trace) {
        return call(ask, caller, card, events);
    }
}

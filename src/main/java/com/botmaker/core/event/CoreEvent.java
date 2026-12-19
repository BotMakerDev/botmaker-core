// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.event;

import com.botmaker.cli.engine.EditStage;
import com.botmaker.cli.engine.PluginView;
import com.botmaker.core.edit.ChangedMethod;
import com.botmaker.core.run.claims.StoredStatus;
import com.botmaker.core.run.debug.DebugSnapshot;
import com.botmaker.plugin.api.TraceLine;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * What the core tells every client attached to a project, whoever caused it: Studio redraws a method another client
 * edited exactly as one it edited itself. A file is named by its path below the bot's source root.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "event")
@JsonSubTypes({
        @JsonSubTypes.Type(value = CoreEvent.MethodsChanged.class, name = "methodsChanged"),
        @JsonSubTypes.Type(value = CoreEvent.HistoryChanged.class, name = "historyChanged"),
        @JsonSubTypes.Type(value = CoreEvent.Diagnostics.class, name = "diagnostics"),
        @JsonSubTypes.Type(value = CoreEvent.RunState.class, name = "runState"),
        @JsonSubTypes.Type(value = CoreEvent.RunOutput.class, name = "runOutput"),
        @JsonSubTypes.Type(value = CoreEvent.RunLogged.class, name = "runLogged"),
        @JsonSubTypes.Type(value = CoreEvent.Recording.class, name = "recording"),
        @JsonSubTypes.Type(value = CoreEvent.RunTraced.class, name = "runTraced"),
        @JsonSubTypes.Type(value = CoreEvent.RunFrame.class, name = "runFrame"),
        @JsonSubTypes.Type(value = CoreEvent.RunProcess.class, name = "runProcess"),
        @JsonSubTypes.Type(value = CoreEvent.RunsStarted.class, name = "runsStarted"),
        @JsonSubTypes.Type(value = CoreEvent.DebugSession.class, name = "debugSession"),
        @JsonSubTypes.Type(value = CoreEvent.DebugPaused.class, name = "debugPaused"),
        @JsonSubTypes.Type(value = CoreEvent.DebugFollowed.class, name = "debugFollowed"),
        @JsonSubTypes.Type(value = CoreEvent.SourcesChanged.class, name = "sourcesChanged"),
        @JsonSubTypes.Type(value = CoreEvent.InputAsked.class, name = "inputAsked"),
        @JsonSubTypes.Type(value = CoreEvent.InputAnswered.class, name = "inputAnswered"),
        @JsonSubTypes.Type(value = CoreEvent.RunStatus.class, name = "runStatus"),
        @JsonSubTypes.Type(value = CoreEvent.Status.class, name = "status"),
        @JsonSubTypes.Type(value = CoreEvent.Opened.class, name = "opened"),
        @JsonSubTypes.Type(value = CoreEvent.LibrariesResolved.class, name = "librariesResolved"),
        @JsonSubTypes.Type(value = CoreEvent.PluginViewed.class, name = "pluginViewed"),
        @JsonSubTypes.Type(value = CoreEvent.PluginChecking.class, name = "pluginChecking"),
        @JsonSubTypes.Type(value = CoreEvent.Refusal.class, name = "refusal"),
        @JsonSubTypes.Type(value = CoreEvent.ToolCallStarted.class, name = "toolCallStarted"),
        @JsonSubTypes.Type(value = CoreEvent.ToolCallStep.class, name = "toolCallStep"),
        @JsonSubTypes.Type(value = CoreEvent.ToolCallProgress.class, name = "toolCallProgress"),
        @JsonSubTypes.Type(value = CoreEvent.ToolCallEnded.class, name = "toolCallEnded")})
public sealed interface CoreEvent {

    /**
     * An accepted edit, an undo or a change on disk reshaped methods of one file. A method's id is its place in the
     * file, so adding or removing one renumbers those after it: {@code methods} holds every method whose source or
     * id changed, renumbered ones too, and {@code removed} the ids the file no longer has.
     *
     * <p>{@code source} is the whole file after the change, which is what a client draws from: a file's imports, fields
     * and class headers are in no method, and a client parses one text rather than splicing methods into its copy
     * (2026-11-05, the user's call). A client keeps whatever it drew of a method not listed. {@code newNamesUnchosen}
     * says the names the change brought are the editor's guesses, shown as not yet chosen by the user.
     */
    record MethodsChanged(String file, List<ChangedMethod> methods, List<String> removed, String source,
                          boolean newNamesUnchosen) implements CoreEvent {
        public MethodsChanged {
            requireFile(file);
            methods = methods == null ? List.of() : List.copyOf(methods);
            removed = removed == null ? List.of() : List.copyOf(removed);
            if (source == null) throw new IllegalArgumentException("a change carries the file's source");
        }
    }

    /**
     * The project's history moved: an edit was recorded, or a step was undone or redone. The labels are the steps in
     * the words an Undo menu shows, {@code ""} when there is none.
     */
    record HistoryChanged(boolean canUndo, boolean canRedo, String undoLabel, String redoLabel) implements CoreEvent {
        public HistoryChanged {
            undoLabel = undoLabel == null ? "" : undoLabel;
            redoLabel = redoLabel == null ? "" : redoLabel;
        }
    }

    /**
     * The problems in one file, all of them: an empty list clears the file's marks. A run's check tells them before it
     * compiles (since plan phase 7a): a slot left empty, a deprecated call, a {@code main} that never starts the bot.
     */
    record Diagnostics(String file, List<Problem> problems) implements CoreEvent {
        public Diagnostics {
            requireFile(file);
            problems = problems == null ? List.of() : List.copyOf(problems);
        }

        /** One problem, on the node it names ({@code ""} when it sits on no node) and its 1-based line. */
        public record Problem(String nodeId, Severity severity, int line, String message) {
            public Problem {
                nodeId = nodeId == null ? "" : nodeId;
                if (severity == null) throw new IllegalArgumentException("a problem has a severity");
                if (message == null) throw new IllegalArgumentException("a problem has a message");
            }
        }

        /** {@code INFO} is advice that stops nothing, such as a {@code main} that never starts the bot. */
        public enum Severity { ERROR, WARNING, INFO }
    }

    /** Where the bot's run is; {@code detail} says why it ended, or is empty. */
    record RunState(Phase phase, String detail) implements CoreEvent {
        public RunState {
            if (phase == null) throw new IllegalArgumentException("a run state has a phase");
            detail = detail == null ? "" : detail;
        }

        public enum Phase { COMPILING, RUNNING, PAUSED, ENDED }
    }

    /** Text the running bot printed, in the order it printed it. */
    record RunOutput(Stream stream, String text) implements CoreEvent {
        public RunOutput {
            if (stream == null) throw new IllegalArgumentException("run output names its stream");
            if (text == null) throw new IllegalArgumentException("run output has text");
        }

        public enum Stream { OUT, ERR }
    }

    /**
     * The bot's process ended after a run (not a try or a debug session), after its {@link RunState} ended: its run
     * folder is written and its problems can be reported. {@code folder} is that folder's absolute path, empty when it
     * kept no log.
     */
    record RunLogged(String folder) implements CoreEvent {
        public RunLogged {
            folder = folder == null ? "" : folder;
        }
    }

    /**
     * The recording of a run as a video turned {@code state}, or ended (2026-12-15): {@code file} is the absolute path
     * of a video just saved, {@code why} why a recording made none; both empty for a change of the switch alone.
     */
    record Recording(State state, String file, String why) implements CoreEvent {
        public Recording {
            if (state == null) throw new IllegalArgumentException("a recording has a state");
            file = file == null ? "" : file;
            why = why == null ? "" : why;
        }

        /** {@code ARMED}: the next run is recorded; {@code GOING}: the run is being recorded. */
        public enum State { OFF, ARMED, GOING }

        /**
         * What a video shows (2026-12-15, the user's call: a choice on ● Record): {@code BOXED} each picture painted
         * by the run's views with what the run found and did, as the plugin's own windows draw it; {@code PLAIN} the
         * game's screen alone.
         */
        public enum Look { BOXED, PLAIN }

        /** As a tool says it; empty when nothing is or was recorded. */
        public String words() {
            String now = switch (state) {
                case GOING -> "The run is being recorded as a video.";
                case ARMED -> "The next run is recorded as a video.";
                case OFF -> "";
            };
            String before = !why.isEmpty() ? why : file.isEmpty() ? "" : "The last video: " + file;
            return (now + " " + before).strip();
        }
    }

    /**
     * One line of the running bot's trace, the contract's {@link TraceLine} in plain parts: {@code level} is its
     * level's id, {@code atLine} its source line ({@code -1} when the bot did not know), {@code where} the part of the
     * screen it is about, or null.
     */
    record RunTraced(long atMillis, String level, String source, String text, int count, String writerClass,
                     String writerMethod, String className, int atLine, Region where,
                     Map<String, String> values) implements CoreEvent {

        /** A part of the screen, in desktop pixels. */
        public record Region(int x, int y, int width, int height) {
        }

        public static RunTraced of(TraceLine line) {
            return new RunTraced(line.at().toEpochMilli(), line.level().id(), line.source(), line.text(), line.count(),
                    line.writerClass(), line.writerMethod(), line.className(), line.line().orElse(-1),
                    line.where().map(at -> new Region(at.x(), at.y(), at.width(), at.height())).orElse(null),
                    line.values());
        }

        /** The contract's line this event carries. */
        public TraceLine traceLine() {
            return new TraceLine(Instant.ofEpochMilli(atMillis), TraceLine.Level.fromId(level), source, text, count,
                    writerClass, writerMethod, className, atLine > 0 ? OptionalInt.of(atLine) : OptionalInt.empty(),
                    where == null ? Optional.empty()
                            : Optional.of(new TraceLine.Region(where.x(), where.y(), where.width(), where.height())),
                    values);
        }
    }

    /**
     * A telemetry frame the core does not read, as the bytes the bot wrote: what a plugin's listener decodes.
     *
     * @param runId the run it came from, by its registry id; empty for a run held in none (a try, a debug session)
     * @param lone  true for the project's one run (Run, Try, Debug), what {@code Runs.onTelemetry} hears; false for one
     *              of several runs started at once, heard only by a watch of its id (2026-12-15, plan
     *              {@code 2026-12-15-explore-live-runs.md})
     */
    record RunFrame(String runId, boolean lone, byte[] payload) implements CoreEvent {
        public RunFrame {
            runId = runId == null ? "" : runId;
            if (payload == null) throw new IllegalArgumentException("a frame has its bytes");
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof RunFrame frame && runId.equals(frame.runId) && lone == frame.lone
                    && Arrays.equals(payload, frame.payload);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * runId.hashCode() + Boolean.hashCode(lone)) + Arrays.hashCode(payload);
        }
    }

    /** The bot's process started as {@code pid}, what a client's pause signals; it is gone at the run's end. */
    record RunProcess(long pid) implements CoreEvent {
    }

    /**
     * A start of several runs did what it could (spec {@code 2026-11-15-run-claims-design.md} §5), told before its
     * answer.
     *
     * @param asked    the start's {@code Request.RunSeveral} token
     * @param words   {@code "7 of 11 started: …"}, with every reason fewer started; {@code "7 of 11 can run: …"} for
     *                 a count
     * @param runs     each run started, in row order; for a count, each row that could, with no run id
     * @param warnings what the runs should be told: a pool that did not read
     * @param offers   the plugins' ways to raise capacity, by title: listed, never run by being told
     * @param counted  a count, which started none: its runs have no run id; every started run has one
     */
    record RunsStarted(String asked, String words, List<Started> runs, List<String> warnings, List<String> offers,
                       boolean counted) implements CoreEvent {
        public RunsStarted {
            if (asked == null || asked.isBlank()) throw new IllegalArgumentException("a start of runs names its ask");
            if (words == null || words.isBlank()) throw new IllegalArgumentException("a start of runs says what it did");
            runs = runs == null ? List.of() : List.copyOf(runs);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
            offers = offers == null ? List.of() : List.copyOf(offers);
            for (Started run : runs) {
                if (counted != run.runId().isEmpty()) {
                    throw new IllegalArgumentException(counted ? "a count's row has no run id"
                            : "a started run has its run id");
                }
            }
        }

        /**
         * One run started, or for a count one that could.
         *
         * @param row   its row, from 1
         * @param runId its id in the live runs; empty for a count, which starts none
         * @param picks what it was dealt, by each pool's parameter
         * @param notes what the pools' owners said about its row, which the Runs window shows with ⚠
         */
        public record Started(int row, String runId, Map<String, List<String>> picks, List<String> notes) {
            public Started {
                runId = runId == null ? "" : runId;
                picks = picks == null ? Map.of() : Map.copyOf(picks);
                notes = notes == null ? List.of() : List.copyOf(notes);
            }

            /** How a row's notes read after it, the Runs window's and {@code run_bot}'s: {@code " ⚠ a; b"}, or "". */
            public static String marked(List<String> notes) {
                return notes.isEmpty() ? "" : " ⚠ " + String.join("; ", notes);
            }
        }
    }

    /** A debug session started, ran on after a pause, or finished. */
    record DebugSession(Phase phase) implements CoreEvent {
        public DebugSession {
            if (phase == null) throw new IllegalArgumentException("a debug session has a phase");
        }

        public enum Phase { STARTED, RESUMED, FINISHED }
    }

    /**
     * The debuggee stopped at {@code line} of {@code file}, or outside the bot's own code when {@code file} is empty,
     * its frames read in {@code snapshot}.
     */
    record DebugPaused(String file, int line, DebugSnapshot snapshot) implements CoreEvent {
        public DebugPaused {
            file = file == null ? "" : file;
            if (snapshot == null) throw new IllegalArgumentException("a pause has its snapshot");
        }
    }

    /** One window of Follow: the line the bot was last on, every line it ran, and whether it came round to one again. */
    record DebugFollowed(Place latest, List<Place> hits, boolean looping) implements CoreEvent {
        public DebugFollowed {
            if (latest == null) throw new IllegalArgumentException("a window of Follow saw a line");
            hits = hits == null ? List.of() : List.copyOf(hits);
        }

        /** A line of one of the bot's files. */
        public record Place(String file, int line) {
        }
    }

    /**
     * Files other than the open one changed on disk, by another's write: read them there. The names go without their
     * text: a parameter's value stays on disk, and a client reads what is there by the time it looks.
     */
    record SourcesChanged(List<String> files) implements CoreEvent {
        public SourcesChanged {
            files = files == null ? List.of() : List.copyOf(files);
        }
    }

    /**
     * The running bot asks its user a question ({@code Ask.choice(…)}); a client answers {@code id}. {@code kind} is a
     * {@code TelemetryEvent.Ask.Kind} id and stays a string, as on the bot's wire, so a kind a newer bot adds still
     * reads; a client asks one it does not know as plain text. {@code line} is the bot's source line asking, {@code -1}
     * when unknown.
     *
     * <p>{@code runId} is the asking run's id in the run registry, empty when it is held in none; {@code plugin} the
     * coordinate of the plugin whose status {@code card} the ask shows (2026-11-29), its pictures files of the registry
     * as {@link RunStatus}'s are; both empty and the card none for an ask with no card, which a client asks as before.
     *
     * <p>{@code type} and {@code start} (2026-12-18): a {@code value} question's binary type name and its first value
     * spelled as Java, blank otherwise. A {@code one} or {@code ordered} question is answered with the positions of
     * its choices from 0 ({@code 2,0}), a {@code value} with its Java (the contract's {@code ask.Question} and {@code ask.Answer}).
     */
    record InputAsked(long id, String kind, String prompt, List<String> choices, int line, String runId,
                      String plugin, StoredStatus card, String type, String start) implements CoreEvent {
        public InputAsked {
            kind = kind == null ? "" : kind;
            prompt = prompt == null ? "" : prompt;
            choices = choices == null ? List.of() : List.copyOf(choices);
            runId = runId == null ? "" : runId;
            plugin = plugin == null ? "" : plugin;
            card = card == null ? RunStatus.NONE : card;
            type = type == null ? "" : type;
            start = start == null ? "" : start;
        }

        /** A question of one of the older kinds, with no value's type. */
        public InputAsked(long id, String kind, String prompt, List<String> choices, int line, String runId,
                          String plugin, StoredStatus card) {
            this(id, kind, prompt, choices, line, runId, plugin, card, "", "");
        }

        /** Whether the ask shows a plugin's card. */
        public boolean carded() {
            return !card.headline().isEmpty();
        }
    }

    /**
     * Ask {@code id} was answered, by whichever client answered first (Studio, the Remote Pilot's phone): every client
     * drops it, so it is answered once (2026-11-29).
     */
    record InputAnswered(long id) implements CoreEvent {
    }

    /**
     * How run {@code runId} goes, as its plugin {@code plugin} told it (2026-11-29, replacing {@code RunWaiting}): the
     * plugin's headline, progress, facts, pictures and whether the run waits on its user, the card's amber state. A
     * status with an empty headline takes the plugin's last back; a run's end takes back each one it told. Its pictures
     * are files of the run registry ({@link StoredStatus.Shot#in} {@code RunRegistry.folder()}), which hold them while
     * the run is live. {@code runId} is empty for a run held in no registry, whose status has no pictures.
     */
    record RunStatus(String runId, String plugin, StoredStatus status) implements CoreEvent {

        /** The status that takes a plugin's last back. */
        public static final StoredStatus NONE = new StoredStatus("", 0, 0, List.of(), List.of(), false, 0);

        public RunStatus {
            runId = runId == null ? "" : runId;
            plugin = plugin == null ? "" : plugin;
            status = status == null ? NONE : status;
        }

        /** Whether this takes the plugin's last status back. */
        public boolean isNone() {
            return status.headline().isEmpty();
        }
    }

    /**
     * What the open did to the project (plan phase 10d): one line per migration, restored file or absent plugin owner,
     * in the order it happened ({@code ProjectOpenMigrations}). Told to a client as it attaches, after
     * {@link LibrariesResolved}.
     */
    record Opened(List<String> report) implements CoreEvent {
        public Opened {
            report = report == null ? List.of() : List.copyOf(report);
        }
    }

    /** A line for the user's status bar: what a compile, a run or a debug session is doing now. */
    record Status(String message) implements CoreEvent {
        public Status {
            if (message == null) throw new IllegalArgumentException("a status has a message");
        }
    }

    /**
     * What the project's libraries resolved to (plan phase 10c): the jars, and one {@code group:artifact:version —
     * reason} line per dependency that did not resolve. Told to a client as it attaches and after each reload, before
     * the answer, so a client binds its own copy of the plugins to what the core bound and resolves no pom itself.
     */
    record LibrariesResolved(List<String> jars, List<String> problems) implements CoreEvent {
        public LibrariesResolved {
            jars = jars == null ? List.of() : List.copyOf(jars);
            problems = problems == null ? List.of() : List.copyOf(problems);
        }
    }

    /**
     * What an open plugin project's window draws (plan {@code 2026-12-19-plugin-project.md} phase 4): the engine's
     * {@code view} of the plugin in {@code plugin}, read again after each edit and each change on its disk, told to each
     * channel that looked at it. {@code version} counts the reads; an edit names the one it was made on.
     *
     * @param said   what the edit or try that led to this read said, one line each (the edit's
     *               {@code PluginEngine.Answer.summary}, plan {@code 2026-12-19-plugin-window-guidance.md} phase 2);
     *               empty after a look or a change on disk
     * @param trying the folder of the bot the plugin is tried in (phase 8, {@code Request.PluginTry}); empty with none
     * @param report the edit's whole report, the engine's lines, which the window shows only when asked; empty when no
     *               edit led to this read
     * @param showcase the folder of the plugin's showcase bot (plan {@code 2026-12-19-plugin-window-guidance.md} phase
     *                 7, {@code Request.PluginShowcase}); empty before the <i>Looks like</i> tab asked for it
     */
    record PluginViewed(String plugin, PluginView view, long version, List<String> said, String trying,
                        List<String> report, String showcase) implements CoreEvent {
        public PluginViewed {
            if (plugin == null || plugin.isBlank()) throw new IllegalArgumentException("a plugin's view names its folder");
            if (view == null) throw new IllegalArgumentException("a plugin's view carries the view");
            said = said == null ? List.of() : List.copyOf(said);
            trying = trying == null ? "" : trying;
            report = report == null ? List.of() : List.copyOf(report);
            showcase = showcase == null ? "" : showcase;
        }

        /** A view with no showcase asked for yet. */
        public PluginViewed(String plugin, PluginView view, long version, List<String> said, String trying,
                            List<String> report) {
            this(plugin, view, version, said, trying, report, "");
        }
    }

    /**
     * An edit of the plugin in {@code plugin} reached {@code stage} (plan {@code 2026-12-19-plugin-window-guidance.md}
     * phase 2), told to each channel watching it; the edit's {@link PluginViewed} ends it.
     */
    record PluginChecking(String plugin, EditStage stage) implements CoreEvent {
        public PluginChecking {
            if (plugin == null || plugin.isBlank()) throw new IllegalArgumentException("a plugin's stage names its folder");
            stage = stage == null ? EditStage.UNKNOWN : stage;
        }
    }

    /** An edit to this file was refused: told to every client, so one that did not ask still sees why. */
    record Refusal(String file, String reason) implements CoreEvent {
        public Refusal {
            requireFile(file);
            if (reason == null || reason.isBlank()) throw new IllegalArgumentException("a refusal says why");
        }
    }

    /**
     * An MCP call of a tool the core serves began, whoever serves it: the core, a bound plugin, or a client it is
     * forwarded to (spec {@code 2026-11-11-assistant-window-design.md}). Told to every attached client, with or without
     * a project open. {@code plugin} is the serving plugin's name, empty for the core's or Studio's own tools;
     * {@code arguments} the call's arguments as JSON; {@code atMillis} when it began, in epoch milliseconds.
     */
    record ToolCallStarted(long call, String tool, String plugin, String arguments, long atMillis) implements CoreEvent {
        public ToolCallStarted {
            if (tool == null || tool.isBlank()) throw new IllegalArgumentException("a tool call names its tool");
            plugin = plugin == null ? "" : plugin;
            arguments = arguments == null || arguments.isBlank() ? "{}" : arguments;
        }
    }

    /**
     * One thing the call {@code call} did to a device (shared's {@code DeviceSteps}): an ADB command, a frame grab, an
     * install, a window's input. {@code device} is its endpoint, or "window"; {@code result} the start of what came back
     * or why it failed; {@code atMillis} when it began, in epoch milliseconds.
     */
    record ToolCallStep(long call, String device, String command, boolean ok, String result, long atMillis,
                        long millis) implements CoreEvent {
        public ToolCallStep {
            device = device == null ? "" : device;
            command = command == null ? "" : command;
            result = result == null ? "" : result;
        }
    }

    /** A running step of the call {@code call} is at {@code done} of {@code total} (an install's upload, in bytes). */
    record ToolCallProgress(long call, String device, String command, long done, long total) implements CoreEvent {
        public ToolCallProgress {
            device = device == null ? "" : device;
            command = command == null ? "" : command;
        }
    }

    /**
     * The call {@code call} answered, after {@code millis}: its outcome and its reply, part by part. {@code elsewhere}
     * counts the device steps that ran meanwhile on a thread not carrying any call's scope (a plugin's own executor, a
     * bot's capture): perhaps this call's, never listed under it. {@code extras} are what the reply's {@code _meta}
     * said for a watcher to draw ({@code assist.ReplyMeta}).
     */
    record ToolCallEnded(long call, Outcome outcome, List<Part> reply, long millis, long elsewhere, Extras extras)
            implements CoreEvent {
        public ToolCallEnded {
            if (outcome == null) throw new IllegalArgumentException("a tool call's end has an outcome");
            reply = reply == null ? List.of() : List.copyOf(reply);
            extras = extras == null ? Extras.NONE : extras;
        }

        /** An end whose reply said no extras. */
        public ToolCallEnded(long call, Outcome outcome, List<Part> reply, long millis, long elsewhere) {
            this(call, outcome, reply, millis, elsewhere, Extras.NONE);
        }

        /** Answered; refused ({@code REFUSED: why}, its tool's own no); or failed. */
        public enum Outcome { OK, REFUSED, ERROR }

        /**
         * One part of a reply: a text, or an image as a JPEG thumbnail in base64, {@code width} by {@code height} the
         * image's own size before it was cut down (0 for a text).
         */
        public record Part(Kind kind, String value, int width, int height) {
            public Part {
                if (kind == null) throw new IllegalArgumentException("a reply part has a kind");
                value = value == null ? "" : value;
            }

            /** A part whose own size is not said: a text. */
            public Part(Kind kind, String value) {
                this(kind, value, 0, 0);
            }

            public enum Kind { TEXT, IMAGE }
        }

        /**
         * Where the call touched the screen (one point for a tap, a path for a swipe), in the pixels of the screen it
         * touched; and the methods its edit changed.
         */
        public record Extras(List<Point> tap, List<Changed> changed) {
            public static final Extras NONE = new Extras(List.of(), List.of());

            public Extras {
                tap = tap == null ? List.of() : List.copyOf(tap);
                changed = changed == null ? List.of() : List.copyOf(changed);
            }
        }

        /** A point on a screen, in its pixels. */
        public record Point(int x, int y) {}

        /** A method an edit changed: its file (absolute), its class and its name. */
        public record Changed(String file, String className, String method) {
            public Changed {
                file = file == null ? "" : file;
                className = className == null ? "" : className;
                method = method == null ? "" : method;
            }
        }
    }

    private static void requireFile(String file) {
        if (file == null || file.isBlank()) throw new IllegalArgumentException("an event names its file");
    }
}

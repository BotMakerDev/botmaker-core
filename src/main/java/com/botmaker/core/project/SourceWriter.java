// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import com.botmaker.core.parser.refactor.ReviewMarker;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.compiler.IProblem;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The one way a batch of a bot's source files reaches the disk when no edit session is writing them (2026-12-01, plan
 * {@code 2026-12-01-source-writer.md}): the shape {@code HostValues.upgrade} already has, for the bot. A batch is
 * whole or not at all.
 *
 * <p>In order: a change that leaves a file as it is is dropped; each Java file is parsed in memory and one that does
 * not parse refuses the batch; for {@link Check#COMPILE} the bot with the batch applied is handed to the compiler and
 * a refusal stops the batch; one safety snapshot is taken for the batch; each file is heard by {@link FileJournal}
 * and written through a sibling temp file, moved over the target atomically; when a write fails the files already
 * written are put back, newest first, and a file the batch created is deleted.
 *
 * <p>Nothing here edits a tree: the callers plan their changes (as JDT trees, per the module's rule) and hand the
 * text in. A file that is not Java is written without a parse.
 */
public final class SourceWriter {

    /** One file's new whole text. */
    public record Change(Path file, String text) {}

    /** How far a batch is judged before it is written. */
    public enum Check {
        /**
         * Nothing is judged: the text is the user's own, typed by hand and maybe half written, so a file that does
         * not parse is still theirs to save. The batch is still journaled, atomic and put back whole.
         */
        NONE,
        /** Every Java file parses. */
        PARSE,
        /** Every Java file parses and the bot with the batch applied compiles. */
        COMPILE
    }

    /** What a batch came to: {@code written}, or why not, one line per file or reason. */
    public record Result(boolean written, List<String> failed) {}

    /** Whether the bot compiles with {@code after} (absolute path to new text) applied; the refusal, or empty. */
    @FunctionalInterface
    public interface Compile {
        Optional<String> refuse(Map<Path, String> after);
    }

    private final ProjectConfig config;
    private final Compile compile;

    /**
     * @param config  the project, for the safety snapshot; null takes none (tests)
     * @param compile what {@link Check#COMPILE} asks; null when the caller never asks it
     */
    public SourceWriter(ProjectConfig config, Compile compile) {
        this.config = config;
        this.compile = compile;
    }

    /** A writer that parses only. */
    public static SourceWriter of(ProjectConfig config) {
        return new SourceWriter(config, null);
    }

    /** Writes {@code changes} as one batch named {@code label} in the project's history. */
    public Result write(String label, List<Change> changes, Check check) {
        if (check == Check.COMPILE && compile == null) {
            throw new IllegalStateException("This SourceWriter has no compiler; COMPILE was asked.");
        }
        Map<Path, String> after = new LinkedHashMap<>();
        Map<Path, String> was = new LinkedHashMap<>();
        for (Change change : changes) {
            Path file = change.file().toAbsolutePath().normalize();
            String before = read(file);
            if (change.text().equals(before)) continue;
            after.put(file, change.text());
            was.put(file, before);
        }
        if (after.isEmpty()) return new Result(true, List.of());

        List<String> unparsed = new ArrayList<>();
        if (check != Check.NONE) after.forEach((file, text) -> {
            if (!file.getFileName().toString().endsWith(".java")) return;
            IProblem problem = SourceParser.firstSyntaxError(SourceParser.parse(JavaLevel.LATEST, text));
            if (problem != null) unparsed.add(file.getFileName() + ": " + problem.getMessage());
        });
        if (!unparsed.isEmpty()) return new Result(false, unparsed);

        if (check == Check.COMPILE) {
            Optional<String> refused = compile.refuse(after);
            if (refused.isPresent()) return new Result(false, List.of(refused.get()));
        }

        ReviewMarker.snapshot(config, label);
        List<Path> written = new ArrayList<>();
        for (Map.Entry<Path, String> entry : after.entrySet()) {
            Path file = entry.getKey();
            FileJournal.heard(file, was.get(file), false);
            try {
                replace(file, entry.getValue());
                written.add(file);
            } catch (IOException e) {
                List<String> failed = new ArrayList<>();
                failed.add(file.getFileName() + ": " + e.getMessage());
                for (int i = written.size() - 1; i >= 0; i--) {
                    Path back = written.get(i);
                    try {
                        if (was.get(back) == null) Files.deleteIfExists(back);
                        else replace(back, was.get(back));
                    } catch (IOException stuck) {
                        failed.add(back.getFileName() + " could not be put back: " + stuck.getMessage());
                    }
                }
                return new Result(false, failed);
            }
        }
        return new Result(true, List.of());
    }

    /** The file's text, or null when it is not there or cannot be read (written either way). */
    private static String read(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.readString(file) : null;
        } catch (IOException unreadable) {
            return null;
        }
    }

    /** {@code text} into {@code file} through a temp file beside it, moved over atomically when the disk can. */
    private static void replace(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), ".source-writer", ".tmp");
        try {
            Files.writeString(temp, text);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException plain) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}

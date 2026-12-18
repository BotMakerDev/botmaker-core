// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.Coordinate;
import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.project.BotIdentity;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.services.MavenService;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.index.nav.Usages;
import com.botmaker.java.parse.BotParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A rename in the bot reaching the values on this PC that spell the renamed name ({@link BotValues}): an enum constant
 * a stored list holds, a class it imports. Planned before the bot's rename lands, while the stored sources still bind
 * against the bot as it is; each use is found by its binding, as the bot's own rename finds its uses, never by its
 * text. Applied once the bot's rename landed, one commit of the values.
 */
public final class ValueRenames {

    private ValueRenames() {}

    /** The values' rewrites a rename owes, written by {@link #apply}. */
    public record Pending(BotValues values, Map<Path, String> rewrites, String label) {

        /** Nothing to rewrite. */
        public static final Pending NONE = new Pending(null, Map.of(), "");

        public Pending {
            rewrites = Map.copyOf(rewrites);
        }

        /** Writes the rewrites as one commit; empty when written or there were none, else why not. */
        public Optional<String> apply() {
            return rewrites.isEmpty() ? Optional.empty() : values.rewrite(rewrites, label);
        }
    }

    /**
     * What renaming the declaration named at {@code start} in {@code file} to {@code newName} owes the bot's values on
     * this PC: {@link Pending#NONE} for a local, a name that does not resolve, or values that never spell it.
     */
    public static Pending plan(ProjectConfig config, BotIndex index, Path file, int start, String newName) {
        Optional<Coordinate> bot = MavenService.readIdentity(config.projectPath()).flatMap(BotIdentity::toCoordinate);
        if (bot.isEmpty()) return Pending.NONE;
        return plan(BotValues.of(HostFolders.root(), bot.get()), index, file, start, newName);
    }

    /** {@link #plan(ProjectConfig, BotIndex, Path, int, String)} over {@code values}. */
    static Pending plan(BotValues values, BotIndex index, Path file, int start, String newName) {
        Path at = file.toAbsolutePath().normalize();
        IBinding binding = index.read(units -> Usages.bindingAt(units.get(at), start));
        if (binding == null || binding instanceof IVariableBinding variable && !variable.isField()) return Pending.NONE;
        String key = Usages.keyOf(binding);
        String oldName = binding.getName();
        if (key == null || oldName.equals(newName)) return Pending.NONE;
        BotParser parser = index.parser();
        Map<Path, String> rewrites = new LinkedHashMap<>();
        values.sources().forEach((path, text) -> {
            if (!text.contains(oldName)) return;
            CompilationUnit unit = parser.parse(path, text);
            List<Integer> starts = Usages.in(path, text, unit, key).stream().map(Usages.Usage::start).toList();
            String rewritten = Usages.renamed(text, starts, oldName, newName);
            if (!rewritten.equals(text)) rewrites.put(path, rewritten);
        });
        return new Pending(values, rewrites, "Renamed " + oldName + " to " + newName + " in the bot");
    }
}

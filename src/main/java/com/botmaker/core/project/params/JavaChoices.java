// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.core.plugin.HostFolders;
import com.botmaker.core.plugin.PluginHost;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.ProjectFile;
import com.botmaker.core.project.ProjectState;
import com.botmaker.core.project.ProjectWrites;
import com.botmaker.core.run.values.FactStore;
import com.botmaker.core.services.BotSources;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.grammar.ValueTypes;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.index.ChoiceReader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The bot's choices as the Parameters window offers them (2026-12-18, plan {@code 2026-12-12-ask-once-choices.md} phase
 * 6b): a list parameter a {@code @Choices} class ranks is edited by ticking and ranking the names its fact holds, kept
 * by runs on this PC for every account. The facts are read, never written; a scope that does not read offers nothing.
 */
public final class JavaChoices {

    private JavaChoices() {}

    /** Every choice of the bot's {@code @Choices} classes, file by file; one that does not read says why. */
    public static List<ChoiceReader.Reading> read(ProjectConfig config, ProjectState state) {
        if (config == null) return List.of();
        BotIndex index = BotSources.index(config, state);
        return index.memo(PluginHost.managedValues(), List.of(ChoiceReader.class), units -> {
            List<ChoiceReader.Reading> out = new ArrayList<>();
            units.forEach((file, unit) -> out.addAll(ChoiceReader.read(unit, index.sources().get(file))));
            return List.copyOf(out);
        });
    }

    /**
     * Declares {@code shape} in the bot's own {@code @Choices} class, created in {@code params/bot/} when the bot has
     * none, once it reads as the run and the window will read it, checked on the bot as it would be before anything is
     * written: empty when written, else why not, nothing written.
     */
    public static Optional<String> put(ProjectConfig config, ProjectState state, ChoiceEdits.Shape shape) {
        if (config == null) return Optional.of("No project is open.");
        Path file = JavaParameters.ownGroupFile(config, shape.className()).toAbsolutePath().normalize();
        String pack = config.parametersPackage() + "." + JavaParameterSource.BOT;
        boolean made = !Files.isRegularFile(file);
        Optional<String> before = made ? Optional.of(ChoiceEdits.emptyClass(pack, shape.className()))
                : JavaParameters.currentSource(state, file);
        if (before.isEmpty()) return Optional.of(shape.className() + " could not be read.");
        String after = ChoiceEdits.put(before.get(), shape);
        if (after.equals(before.get())) {
            return Optional.of(shape.className() + " is not a @Choices class of the bot's, or its choice "
                    + shape.name() + " is already that one.");
        }
        BotIndex planned = BotSources.index(config, state).with(Map.of(file, after));
        ChoiceReader.Reading reading = planned.read(units -> {
            var unit = units.get(file);
            return unit == null ? null : ChoiceReader.read(unit, after).stream()
                    .filter(each -> each.method().equals(shape.name())).findFirst().orElse(null);
        });
        if (reading == null) return Optional.of(shape.className() + "." + shape.name() + " does not read as a choice.");
        if (!reading.reads()) return Optional.of(reading.problem());
        if (made) {
            if (!ProjectWrites.create(config, file, after, "Create " + shape.className())) {
                return Optional.of(shape.className() + " could not be written.");
            }
            // Known to the editor at once, as a new group is.
            if (state != null && state.getFile(file).isEmpty()) state.addFile(new ProjectFile(file, after));
            return Optional.empty();
        }
        return JavaParameters.rewrite(config, state, file, source -> ChoiceEdits.put(source, shape)) ? Optional.empty()
                : Optional.of(shape.className() + " could not be written.");
    }

    /** The choice that ranks the bot's own group {@code className}'s {@code method}; empty when none does. */
    public static Optional<ChoiceReader.Reading> ranking(ProjectConfig config, List<ChoiceReader.Reading> choices,
                                                         String className, String method) {
        String owner = config.parametersPackage() + "." + JavaParameterSource.BOT + "." + className;
        return choices.stream().filter(ChoiceReader.Reading::reads)
                .filter(choice -> choice.ranks().filter(ranks -> ranks.owner().equals(owner)
                        && ranks.method().equals(method)).isPresent())
                .findFirst();
    }

    /**
     * The names offered for each of the bot's own {@code rows} a choice ranks, by {@link JavaParameter#qualified}: a
     * plugin's row is never ranked, a row with nothing kept is left out. The declarations are read once.
     */
    public static Map<String, List<String>> offered(ProjectConfig config, ProjectState state, List<JavaParameter> rows) {
        List<ChoiceReader.Reading> choices = read(config, state);
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (choices.isEmpty()) return out;
        BotMarks.Declared[] declared = {null};
        for (JavaParameter row : rows) {
            if (row.declaredByPlugin()) continue;
            ranking(config, choices, row.className(), row.name()).ifPresent(choice -> {
                if (declared[0] == null) declared[0] = BotMarks.declared(config, state, PluginHost.plugins());
                List<String> names = offered(declared[0], choice);
                if (!names.isEmpty()) out.put(row.qualified(), names);
            });
        }
        return out;
    }

    /**
     * The names {@code choice}'s fact holds in every scope of this PC, each once, scope by scope in folder order: what
     * every account's runs have seen. Empty when the bot declares no such fact or nothing is kept.
     */
    static List<String> offered(BotMarks.Declared declared, ChoiceReader.Reading choice) {
        if (choice.fact().isEmpty()) return List.of();
        ChoiceReader.Named fact = choice.fact().get();
        Optional<GroupName> group = GroupName.ofBinaryName(fact.owner());
        if (group.isEmpty()) return List.of();
        Optional<ParamDeclaration> declaration = declared.at(group.get(), fact.method());
        if (declaration.isEmpty()) return List.of();
        // No version asked: a read here must never repair the store, which only a run's own declarations may.
        FactStore store = FactStore.of(HostFolders.root(), declaration.get().key().owner());
        ValueGrammar grammar = PluginHost.grammar();
        Set<String> names = new LinkedHashSet<>();
        for (String folder : scopes(store.folder())) {
            FactStore.Fact kept = store.facts(folder, declared).get(declaration.get().key());
            if (kept == null) continue;
            grammar.valueOf(ValueTypes.listOf(String.class), kept.java())
                    .filter(value -> value instanceof List<?>)
                    .ifPresent(value -> ((List<?>) value).stream()
                            .filter(each -> each instanceof String text && !text.isBlank())
                            .forEach(each -> names.add((String) each)));
        }
        return List.copyOf(names);
    }

    /** The scope folders under {@code root}: every folder but git's and a build's. */
    private static List<String> scopes(Path root) {
        if (!Files.isDirectory(root)) return List.of();
        try (Stream<Path> listed = Files.list(root)) {
            return listed.filter(Files::isDirectory).map(path -> path.getFileName().toString())
                    .filter(name -> !name.startsWith(".") && !name.equals("target")).sorted().toList();
        } catch (IOException unreadable) {
            return List.of();
        }
    }
}

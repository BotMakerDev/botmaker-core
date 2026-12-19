// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.cli.PluginEngine;
import com.botmaker.plugin.api.assist.AgentReply;
import com.botmaker.plugin.api.assist.AssistantTool;
import com.botmaker.plugin.api.assist.Describe;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code plugin_engine} (2026-12-19, plan {@code 2026-12-19-plugin-engine.md} phase 9): the cli's plugin engine on a
 * plugin folder given by path, for an agent writing a plugin's glue. {@code check} lists the gaps between the library
 * and its plugin, {@code fix} writes their glue, {@code point} writes a fact about a type's calls, {@code edit} what
 * is no gap's fix (plan {@code 2026-12-19-plugin-project.md} phase 3); the words are
 * {@code botmaker plugin check}'s and {@code plugin fix}'s ({@link PluginEngine}). It needs no open bot.
 */
final class PluginEngineTool {

    /** {@code plugin_engine}'s actions. */
    sealed interface Engine {
        @Describe("build the plugin and list its gaps: a factory with no shape, a type Studio cannot read back, an"
                + " overload with no Ref, a type the palette leaves out")
        record Check(@Describe("the plugin's folder, or its repository's") String path) implements Engine {
        }

        @Describe("write the glue of the gaps named, or of every gap, then check again")
        record Fix(@Describe("the plugin's folder, or its repository's") String path,
                   @Describe(value = "members as check prints them; none fixes every gap", optional = true)
                   List<String> gaps) implements Engine {
        }

        @Describe("write a fact about a type's calls as its CallSchema step")
        record Point(@Describe("the plugin's folder, or its repository's") String path,
                     @Describe("exclusive, after, implies, converts or cleared-on") String kind,
                     @Describe("the library type, simple or binary name") String type,
                     @Describe("its calls, as Type::name or as check prints them") List<String> calls)
                implements Engine {
        }

        @Describe("write what is no gap's fix, then check again: hide <member> [why…], show <member>, label"
                + " <member> <label…>, lead <member>, entry-point <member> on|off, fills <factory> [label…], offer"
                + " <type> <category>, drop <type>, add-shape <factory>, remove-shape <factory>, remove-fact <point"
                + " kind> <type> <call>…, dismiss <member|type> <reason…>, undismiss <member|type>")
        record Edit(@Describe("the plugin's folder, or its repository's") String path,
                    @Describe("hide, show, label, lead, entry-point, fills, offer, drop, add-shape, remove-shape,"
                            + " remove-fact, dismiss or undismiss") String kind,
                    @Describe("its words: a member as Type::name or as check prints it, a type by its name, then"
                            + " any text") List<String> words)
                implements Engine {
        }
    }

    private PluginEngineTool() {}

    /** The {@code plugin_engine} tool over {@code engine}. */
    static AssistantTool<AssistantTool.OneOf<Engine>> tool(PluginEngine engine) {
        return AssistantTool.named("plugin_engine").describedAs("A plugin's glue to its library, by the plugin's"
                        + " folder (no bot needed): check, fix, point, edit. As botmaker plugin check and fix.")
                .takesOneOf(Engine.class).handledBy((action, context) -> reply(engine, action));
    }

    /** One engine call at a time: two on one plugin would build its {@code target/} and rewrite its sources at once. */
    private static final Object ONE_AT_A_TIME = new Object();

    private static AgentReply reply(PluginEngine engine, Engine action) {
        synchronized (ONE_AT_A_TIME) {
            return answered(engine, action);
        }
    }

    private static AgentReply answered(PluginEngine engine, Engine action) {
        try {
            PluginEngine.Answer answer = switch (action) {
                case Engine.Check check -> engine.check(folder(check.path()));
                case Engine.Fix fix -> engine.fix(folder(fix.path()), fix.gaps() == null ? List.of() : fix.gaps(),
                        List.of());
                case Engine.Point point -> {
                    if (point.kind() == null || point.type() == null || point.calls() == null
                            || point.calls().isEmpty()) {
                        throw new IllegalArgumentException("a point names its kind, its type and its calls");
                    }
                    List<String> words = new ArrayList<>(List.of(point.kind(), point.type()));
                    words.addAll(point.calls());
                    yield engine.fix(folder(point.path()), List.of(), words);
                }
                case Engine.Edit edit -> {
                    if (edit.kind() == null || edit.words() == null || edit.words().isEmpty()) {
                        throw new IllegalArgumentException("an edit names its kind and its words");
                    }
                    List<String> words = new ArrayList<>(List.of(edit.kind()));
                    words.addAll(edit.words());
                    yield engine.editWords(folder(edit.path()), words);
                }
            };
            return AgentReply.text(answer.text());
        } catch (IllegalArgumentException e) {
            return AgentReply.refused("REFUSED: " + e.getMessage());
        } catch (IOException | RuntimeException e) {
            return AgentReply.refused("the plugin engine failed: " + (e.getMessage() != null ? e.getMessage() : e));
        }
    }

    private static Path folder(String path) {
        if (path == null || path.isBlank()) throw new IllegalArgumentException("path names the plugin's folder");
        Path dir = Path.of(path.strip()).toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) throw new IllegalArgumentException("no folder " + dir);
        return dir;
    }
}

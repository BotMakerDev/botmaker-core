// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.core.calls.CallInputs.Input;
import com.botmaker.core.project.ProjectConfig;
import com.botmaker.java.edit.BotsWriter;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ExpressionMethodReference;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.StringLiteral;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Each call in a bot's sources whose called bot's inputs it cannot hand (spec
 * {@code 2026-12-03-called-bot-inputs-design.md}): {@code Calls.call(Bots.X)} or {@code Calls.bot(Bots.X)…run()}, its
 * {@code .with(Group::method)}s read off the tree, matched by {@link CallInputs#match}. Each refusal is a problem at the
 * call, which stops the compile. A called bot not found on this PC is left to the call, which says so.
 */
public final class CallChecks {

    /** A call that cannot go: its file, its 1-based line, and why, in words. */
    public record Problem(Path file, int line, String why) {}

    private record Site(Path file, int line, String constant, List<String[]> withs) {}

    private CallChecks() {}

    /** The problems of {@code caller}'s calls, the called bots looked for on this PC without the network. */
    public static List<Problem> check(JavaLevel level, Path caller, boolean devMode) throws IOException {
        return check(level, caller, devMode, CalledBots.Places.ofThisPcOffline());
    }

    static List<Problem> check(JavaLevel level, Path caller, boolean devMode, CalledBots.Places places)
            throws IOException {
        List<CalledBots.Link> links = CalledBots.links(caller);
        if (links.isEmpty()) return List.of();
        ProjectConfig config = ProjectConfig.forDirectory(caller);
        Path bots = config.mainPackageDir().resolve(BotsWriter.PACKAGE).resolve(BotsWriter.CLASS + ".java");
        Map<String, CalledBot> constants = constants(level, bots);
        List<Site> sites = sites(level, config.sourceRoot());
        if (sites.isEmpty()) return List.of();
        List<Input> mine = CallInputs.own(level, caller);
        Map<CalledBot, List<Input>> taken = new HashMap<>();
        List<Problem> out = new ArrayList<>();
        for (Site site : sites) {
            CalledBot bot = constants.get(site.constant());
            Optional<CalledBots.Link> link = links.stream().filter(each -> each.bot().equals(bot)).findFirst();
            // a name Bots lacks, or a bot no longer linked, is javac's to refuse
            if (bot == null || link.isEmpty()) continue;
            if (!taken.containsKey(bot)) {
                CalledBots.Source source = CalledBots.find(caller, bot, link.get().version(), devMode, places);
                taken.put(bot, source instanceof CalledBots.Source.Missing ? null
                        : CallInputs.taken(level, source));
            }
            List<Input> theirs = taken.get(bot);
            if (theirs == null) continue;
            List<String> with = site.withs().stream().map(named -> key(named, mine)).toList();
            if (theirs.isEmpty() && with.isEmpty()) continue;
            if (CallInputs.match(theirs, mine, with) instanceof CallInputs.Refused(String why)) {
                out.add(new Problem(site.file(), site.line(), "The call of " + bot.artifactId() + " cannot go: "
                        + why + "."));
            }
        }
        return out;
    }

    /**
     * The key {@code named} ({@code Group} as written, and the method) has among {@code mine}: the one of that group
     * and method, the group compared by its simple name unless written whole; else the name as written, which
     * {@link CallInputs#match} refuses as a parameter the bot lacks.
     */
    private static String key(String[] named, List<Input> mine) {
        String group = named[0];
        String method = named[1];
        boolean whole = group.contains(".");
        return mine.stream()
                .filter(input -> input.method().equals(method)
                        && (whole ? input.owner().equals(group) : input.group().equals(group)))
                .map(Input::key).findFirst().orElse(group + "#" + method);
    }

    /** Each constant of {@code Bots.java} to the bot its {@code CalledBot.from("g:a")} names. */
    private static Map<String, CalledBot> constants(JavaLevel level, Path file) throws IOException {
        Map<String, CalledBot> out = new HashMap<>();
        if (!Files.isRegularFile(file)) return out;
        CompilationUnit unit = SourceParser.parse(level, Files.readString(file));
        for (Object type : unit.types()) {
            if (!(type instanceof TypeDeclaration declared)) continue;
            for (FieldDeclaration field : declared.getFields()) {
                for (Object each : field.fragments()) {
                    VariableDeclarationFragment fragment = (VariableDeclarationFragment) each;
                    if (fragment.getInitializer() instanceof MethodInvocation from
                            && from.arguments().size() == 1
                            && from.arguments().getFirst() instanceof StringLiteral coordinate) {
                        try {
                            out.put(fragment.getName().getIdentifier(), CalledBot.from(coordinate.getLiteralValue()));
                        } catch (IllegalArgumentException ignored) {
                            // not a coordinate: no call names it
                        }
                    }
                }
            }
        }
        return out;
    }

    private static List<Site> sites(JavaLevel level, Path root) throws IOException {
        if (!Files.isDirectory(root)) return List.of();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
        List<Site> out = new ArrayList<>();
        for (Path file : files) {
            String text = Files.readString(file);
            if (!text.contains("Calls")) continue;
            CompilationUnit unit = SourceParser.parse(level, text);
            unit.accept(new ASTVisitor() {
                @Override
                public boolean visit(MethodInvocation call) {
                    String name = call.getName().getIdentifier();
                    if ((name.equals("call") || name.equals("bot")) && call.arguments().size() == 1
                            && call.getExpression() instanceof Name calls
                            && simple(calls).equals("Calls")
                            && call.arguments().getFirst() instanceof Name constant) {
                        out.add(new Site(file, unit.getLineNumber(call.getStartPosition()), simple(constant),
                                withs(call)));
                    }
                    return true;
                }
            });
        }
        return out;
    }

    /** The {@code .with(Group::method)}s chained on {@code call}, each as the group as written and the method. */
    private static List<String[]> withs(MethodInvocation call) {
        List<String[]> out = new ArrayList<>();
        ASTNode at = call;
        while (at.getParent() instanceof MethodInvocation next && next.getExpression() == at
                && next.getName().getIdentifier().equals("with")) {
            if (next.arguments().size() == 1 && next.arguments().getFirst() instanceof ExpressionMethodReference ref
                    && ref.getExpression() instanceof Name group) {
                out.add(new String[] {group.getFullyQualifiedName(), ref.getName().getIdentifier()});
            }
            at = next;
        }
        return out;
    }

    private static String simple(Expression name) {
        String whole = ((Name) name).getFullyQualifiedName();
        return whole.substring(whole.lastIndexOf('.') + 1);
    }
}

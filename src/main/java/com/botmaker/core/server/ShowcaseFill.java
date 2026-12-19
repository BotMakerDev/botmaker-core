// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.SourceWriter;
import com.botmaker.core.project.managed.ManagedHolders;
import com.botmaker.java.grammar.ImportNodes;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueTypes;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.Showcase;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.slot.ValueContext;
import com.botmaker.plugin.api.source.ManagedValue;
import com.botmaker.plugin.api.source.PluginValues;
import com.botmaker.plugin.api.value.ComponentType;
import com.botmaker.plugin.api.value.Expr;
import com.botmaker.plugin.api.value.PluginType;
import com.botmaker.plugin.host.LoadedPlugin;

import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.PrimitiveType;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;
import org.eclipse.jdt.core.dom.VariableDeclarationStatement;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * What a plugin's showcase bot holds (plan {@code 2026-12-19-plugin-window-guidance.md} phase 7): the steps its
 * {@link Showcase} declares, written by the host's own writes, and the class {@value #CLASS} with one method per type
 * of the plugin, {@code static void <type>()} holding a local of the type set to its sample — the declared one, else
 * the type's fresh value. A step that is refused or throws is left out and said; the rest is still written.
 *
 * <p>Run on the showcase's project thread with its plugins bound ({@link OpenProject#filled}).
 */
final class ShowcaseFill {

    /** The package of the showcase's own class. */
    static final String PACKAGE = "com.showcase";

    /** The showcase's own class: an empty {@code main} and the samples. */
    static final String CLASS = "Looks";

    /** The doc comment of {@value #CLASS}, a line each. */
    private static final List<String> DOC = List.of(
            "What each type of the plugin looks like, one method per type: BotMaker writes this class again each",
            "time the plugin is bound here, so a change made by hand does not last.");

    /** What one fill came to: what was left out and why, a line each. */
    record Filled(List<String> said) {
        Filled {
            said = List.copyOf(said);
        }
    }

    private final ProjectConfig config;
    private final LoadedPlugin plugin;
    /** Writes an expression as Java in the showcase: the host's grammar, naming the showcase's constants. */
    private final Function<Expr<?>, Optional<JavaValue>> writer;

    ShowcaseFill(ProjectConfig config, LoadedPlugin plugin, Function<Expr<?>, Optional<JavaValue>> writer) {
        this.config = config;
        this.plugin = plugin;
        this.writer = writer;
    }

    /** The file of {@value #CLASS} in the showcase. */
    static Path looksFile(Path showcase) {
        return showcase.resolve("src/main/java").resolve(PACKAGE.replace('.', '/'))
                .resolve(CLASS + ".java");
    }

    /**
     * Writes {@code showcase}'s steps when {@code steps} (the showcase was just made; a reused one keeps the values it
     * has, its author's or an earlier fill's), then {@value #CLASS} with each type's sample.
     */
    Filled fill(Showcase showcase, boolean steps, PluginValues values, StudioServices services) {
        List<String> said = new ArrayList<>();
        Map<String, Expr<?>> samples = new LinkedHashMap<>();
        for (Showcase.Step step : showcase.steps()) {
            try {
                if (step instanceof Showcase.Sample sample) {
                    samples.put(sample.type().getName(), sample.sample().build(services));
                } else if (steps) {
                    apply(step, values, services).ifPresent(why -> said.add(left(step, why)));
                }
            } catch (RuntimeException | LinkageError e) {
                said.add(left(step, e.getMessage() != null ? e.getMessage() : e.toString()));
            }
        }
        writeLooks(samples, said);
        return new Filled(said);
    }

    /** One step written, or why not. */
    private Optional<String> apply(Showcase.Step step, PluginValues values, StudioServices services) {
        return switch (step) {
            case Showcase.Value value -> {
                Optional<ValueContext> open = values.open(value.value());
                if (open.isEmpty()) {
                    Optional<String> refused = values.create(value.value());
                    if (refused.isPresent()) yield refused;
                    open = values.open(value.value());
                }
                yield open.isEmpty() ? Optional.of("it could not be opened")
                        : open.get().set(value.expr().build(services));
            }
            case Showcase.Constant constant -> added(values, constant.set(), constant.member(),
                    constant.value().build(services));
            case Showcase.Group group -> values.addClass(group.set(), group.name(), group.setup().build(services));
            case Showcase.Resources resources -> copyResources(resources.folder());
            case Showcase.Sample _ -> Optional.empty();
        };
    }

    /** {@code value} added to {@code set} as {@code member}; the host checks the value's type against the set's. */
    @SuppressWarnings("unchecked")
    private static <E> Optional<String> added(PluginValues values, ManagedValue<E> set, PluginValues.Member member,
                                              Expr<?> value) {
        return values.add(set, member, (Expr<? extends E>) value);
    }

    private static String left(Showcase.Step step, String why) {
        String what = switch (step) {
            case Showcase.Value value -> "the value " + value.value().id();
            case Showcase.Constant constant -> constant.member().toString();
            case Showcase.Group group -> "the class " + group.name();
            case Showcase.Sample sample -> "the sample of " + sample.type().getSimpleName();
            case Showcase.Resources resources -> "the files under " + resources.folder();
        };
        return "Left out of the showcase: " + what + ": " + why;
    }

    /** The files under {@code folder} of the plugin's jar or class folder, copied into the showcase's resources. */
    private Optional<String> copyResources(String folder) {
        Path jar = plugin.jar();
        Path into = config.resourcesRoot();
        try {
            if (Files.isDirectory(jar)) {
                copyTree(jar.resolve(folder), into);
            } else {
                // By path, a file system of its own: one by URI clashes with any other open on the same jar.
                try (FileSystem zip = FileSystems.newFileSystem(jar)) {
                    copyTree(zip.getPath(folder), into);
                }
            }
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            return Optional.of(e.getMessage() != null ? e.getMessage() : e.toString());
        }
    }

    private static void copyTree(Path from, Path into) throws IOException {
        if (!Files.isDirectory(from)) throw new IOException("the plugin holds no " + from);
        List<Path> files;
        try (Stream<Path> walk = Files.walk(from)) {
            files = walk.filter(Files::isRegularFile).toList();
        }
        for (Path file : files) {
            // By name, part by part: the jar's paths are another file system's.
            Path target = into;
            for (Path part : from.relativize(file)) target = target.resolve(part.toString());
            Files.createDirectories(target.getParent());
            try (InputStream in = Files.newInputStream(file)) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** The plugin's types, each once, in its declaration's order: its plain types, then its component types. */
    private List<Class<?>> types() {
        StudioPlugin declared = plugin.plugin();
        Map<String, Class<?>> types = new LinkedHashMap<>();
        for (PluginType<?> type : declared.types()) types.putIfAbsent(type.type().getName(), type.type());
        for (ComponentType<?> type : declared.componentTypes()) types.putIfAbsent(type.type().getName(), type.type());
        return List.copyOf(types.values());
    }

    /** The fresh value of {@code type} as the plugin's own type gives it, as an expression; empty with none. */
    private Optional<Expr<?>> fresh(Class<?> type) {
        for (PluginType<?> each : plugin.plugin().types()) {
            if (!each.type().getName().equals(type.getName())) continue;
            Object value = each.fresh();
            if (value != null) return Optional.of(Expr.of(value));
        }
        return Optional.empty();
    }

    /** {@value #CLASS} written whole: an empty {@code main}, then one method per type that has a sample. */
    private void writeLooks(Map<String, Expr<?>> samples, List<String> said) {
        AST ast = JavaLevel.LATEST.newAst();
        TypeDeclaration looks = looks(ast);
        List<Name> imports = new ArrayList<>();
        Set<String> names = new HashSet<>(Set.of("main"));
        for (Class<?> type : types()) {
            Optional<Expr<?>> sample = Optional.<Expr<?>>ofNullable(samples.get(type.getName()))
                    .or(() -> fresh(type));
            if (sample.isEmpty()) {
                said.add("No sample of " + type.getSimpleName() + ": the plugin declares none, and the type has no "
                        + "fresh value.");
                continue;
            }
            Optional<JavaValue> written;
            try {
                written = writer.apply(sample.get());
            } catch (RuntimeException | LinkageError e) {
                written = Optional.empty();
            }
            List<Name> needs = new ArrayList<>();
            Optional<Type> typeNode = ValueTypes.node(ast, type, needs);
            if (written.isEmpty() || typeNode.isEmpty()) {
                said.add("No sample of " + type.getSimpleName() + ": BotMaker could not write it.");
                continue;
            }
            needs.forEach(name -> ImportNodes.add(imports, name));
            written.get().imports().forEach(name -> ImportNodes.add(imports, name));
            sampleMethod(ast, looks, methodName(type, names), typeNode.get(), written.get());
        }
        String text = ManagedHolders.unit(ast, PACKAGE, imports, looks);
        SourceWriter.Result result = SourceWriter.of(config).write("The showcase's samples",
                List.of(new SourceWriter.Change(looksFile(config.projectPath()), text)), SourceWriter.Check.PARSE);
        if (!result.written()) said.add(CLASS + " was not written: " + String.join("; ", result.failed()));
    }

    /** {@value #CLASS} with no sample yet: what a showcase is made with, so its package is read off its {@code main}. */
    static String emptyLooks() {
        AST ast = JavaLevel.LATEST.newAst();
        return ManagedHolders.unit(ast, PACKAGE, List.of(), looks(ast));
    }

    /** {@code static void <method>() { <Type> <method> = <value>; }} added to {@code looks}. */
    @SuppressWarnings("unchecked")
    private static void sampleMethod(AST ast, TypeDeclaration looks, String method, Type type, JavaValue value) {
        VariableDeclarationFragment local = ast.newVariableDeclarationFragment();
        local.setName(ast.newSimpleName(method));
        local.setInitializer(value.copyInto(ast));
        VariableDeclarationStatement declaration = ast.newVariableDeclarationStatement(local);
        declaration.setType(type);
        Block body = ast.newBlock();
        body.statements().add(declaration);
        MethodDeclaration each = ast.newMethodDeclaration();
        each.modifiers().add(ast.newModifier(Modifier.ModifierKeyword.STATIC_KEYWORD));
        each.setReturnType2(ast.newPrimitiveType(PrimitiveType.VOID));
        each.setName(ast.newSimpleName(method));
        each.setBody(body);
        looks.bodyDeclarations().add(each);
    }

    /** The class {@value #CLASS} with its doc comment and an empty {@code main}. */
    @SuppressWarnings("unchecked")
    private static TypeDeclaration looks(AST ast) {
        TypeDeclaration looks = ast.newTypeDeclaration();
        looks.setJavadoc(ManagedHolders.javadoc(ast, DOC));
        looks.modifiers().add(ast.newModifier(Modifier.ModifierKeyword.PUBLIC_KEYWORD));
        looks.setName(ast.newSimpleName(CLASS));

        SingleVariableDeclaration args = ast.newSingleVariableDeclaration();
        args.setType(ast.newArrayType(ast.newSimpleType(ast.newSimpleName("String"))));
        args.setName(ast.newSimpleName("args"));
        MethodDeclaration main = ast.newMethodDeclaration();
        main.modifiers().addAll(ast.newModifiers(Modifier.PUBLIC | Modifier.STATIC));
        main.setReturnType2(ast.newPrimitiveType(PrimitiveType.VOID));
        main.setName(ast.newSimpleName("main"));
        main.parameters().add(args);
        main.setBody(ast.newBlock());
        looks.bodyDeclarations().add(main);
        return looks;
    }

    /** {@code type}'s simple name in lower camel case, a Java name no other method of the class has. */
    static String methodName(Class<?> type, Set<String> taken) {
        String simple = type.getSimpleName();
        String base = simple.isEmpty() ? "sample"
                : simple.substring(0, 1).toLowerCase(Locale.ROOT) + simple.substring(1);
        if (!SourceVersion.isName(base)) base = base + "Sample";
        String name = base;
        for (int i = 2; !taken.add(name); i++) name = base + i;
        return name;
    }
}

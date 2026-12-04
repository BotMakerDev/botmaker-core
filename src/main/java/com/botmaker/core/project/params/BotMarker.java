// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.params.Param;
import com.botmaker.core.project.managed.ManagedHolders;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.SourceFormatter;
import com.botmaker.java.grammar.SourceNames;
import com.botmaker.java.parse.BotParser;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.meta.Migrate;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeMemberDeclaration;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumConstantDeclaration;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.IExtendedModifier;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MarkerAnnotation;
import org.eclipse.jdt.core.dom.MemberValuePair;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.ReturnStatement;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.SimpleType;
import org.eclipse.jdt.core.dom.SingleMemberAnnotation;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.TypeLiteral;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;
import org.eclipse.jdt.core.dom.rewrite.ListRewrite;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The bot's own parameter marker as source (spec {@code 2026-12-04-params-variants-design.md} §2): an annotation in
 * {@code params/bot/}, meta-annotated {@link Param.Marker}, whose nested {@code Id} enum holds one constant per
 * parameter of the bot. Pure, like {@link JavaParameterEdits}: one source in, one source out, unchanged when it cannot
 * do what was asked; {@link BotMarks} is the half that knows files.
 */
public final class BotMarker {

    /** The nested enum every marker declares. */
    public static final String ID = "Id";

    private BotMarker() {}

    /**
     * The marker's simple name for a bot whose entry class is {@code entry}: {@code <Entry>Param}, else
     * {@code <Entry>BotParam}, else a number after it, the first that is none of {@code taken} (a plugin's marker or
     * another type the bot's parameters name).
     */
    public static String nameFor(String entry, Set<String> taken) {
        String first = entry + "Param";
        if (!taken.contains(first)) return first;
        String second = entry + "BotParam";
        if (!taken.contains(second)) return second;
        for (int n = 2; ; n++) {
            if (!taken.contains(second + n)) return second + n;
        }
    }

    /** The constant for the parameter {@code method}: {@code googleAccount} is {@code GOOGLE_ACCOUNT}, made unique. */
    public static String constantFor(String method, Set<String> existing) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < method.length(); i++) {
            char c = method.charAt(i);
            if (Character.isUpperCase(c) && i > 0 && !Character.isUpperCase(method.charAt(i - 1))) out.append('_');
            out.append(Character.toUpperCase(c));
        }
        String base = out.toString();
        if (!existing.contains(base)) return base;
        for (int n = 2; ; n++) {
            if (!existing.contains(base + "_" + n)) return base + "_" + n;
        }
    }

    /** The source of the marker {@code name} in the package {@code pkg}, with no constant yet. */
    @SuppressWarnings("unchecked")
    public static String source(String pkg, String name) {
        AST ast = JavaLevel.LATEST.newAst();
        AnnotationTypeDeclaration marker = ast.newAnnotationTypeDeclaration();
        marker.setName(ast.newSimpleName(name));
        marker.setJavadoc(ManagedHolders.javadoc(ast, List.of(
                "The id of each of the bot's own parameters: one constant per parameter, kept when its method is",
                "renamed. Its values on this computer are stored by this id.")));
        List<IExtendedModifier> modifiers = marker.modifiers();
        MarkerAnnotation meta = ast.newMarkerAnnotation();
        meta.setTypeName(ast.newName(Param.class.getSimpleName() + "." + Param.Marker.class.getSimpleName()));
        modifiers.add(meta);
        modifiers.add(single(ast, Retention.class.getSimpleName(),
                ast.newName(RetentionPolicy.class.getSimpleName() + "." + RetentionPolicy.RUNTIME.name())));
        modifiers.add(single(ast, Target.class.getSimpleName(),
                ast.newName(ElementType.class.getSimpleName() + "." + ElementType.METHOD.name())));
        modifiers.add(ast.newModifier(Modifier.ModifierKeyword.PUBLIC_KEYWORD));
        AnnotationTypeMemberDeclaration value = ast.newAnnotationTypeMemberDeclaration();
        value.setName(ast.newSimpleName("value"));
        value.setType(ast.newSimpleType(ast.newSimpleName(ID)));
        marker.bodyDeclarations().add(value);
        EnumDeclaration id = ast.newEnumDeclaration();
        id.setName(ast.newSimpleName(ID));
        marker.bodyDeclarations().add(id);
        return ManagedHolders.unit(ast, pkg, new LinkedHashSet<>(List.of(Param.class.getCanonicalName(),
                ElementType.class.getCanonicalName(), Retention.class.getCanonicalName(),
                RetentionPolicy.class.getCanonicalName(), Target.class.getCanonicalName())), marker);
    }

    /** Whether {@code unit} declares a marker, its simple name; empty when it declares none. */
    public static Optional<String> declaredIn(CompilationUnit unit) {
        for (Object each : unit.types()) {
            if (each instanceof AnnotationTypeDeclaration type && isMarker(type)) {
                return Optional.of(type.getName().getIdentifier());
            }
        }
        return Optional.empty();
    }

    /** The constants of the marker {@code name}'s {@code Id}, in order; empty when there is no such marker. */
    public static Set<String> constants(String source, String name) {
        Set<String> out = new LinkedHashSet<>();
        EnumDeclaration id = idOf(BotParser.syntax(source), name);
        if (id == null) return out;
        for (Object each : id.enumConstants()) out.add(((EnumConstantDeclaration) each).getName().getIdentifier());
        return out;
    }

    /**
     * The names a new constant of the marker {@code name} must avoid: its constants and its rename rules' names, since
     * a value stored under a rule's name follows the rule.
     */
    public static Set<String> taken(String source, String name) {
        Set<String> out = constants(source, name);
        EnumDeclaration id = idOf(BotParser.syntax(source), name);
        if (id == null) return out;
        for (Object each : id.bodyDeclarations()) {
            if (each instanceof MethodDeclaration method) out.add(method.getName().getIdentifier());
        }
        return out;
    }

    /**
     * {@code source} without the rename rules an older bot's {@code @Param} groups hold (until 2026-12-04:
     * {@code @Migrate(Group.class) static T old(@Migrate.Self Group self)}), and its {@code Migrate} import when no
     * other rule is left. A renamed parameter keeps its id, so they say nothing now.
     */
    public static String withoutGroupRules(String source) {
        if (!source.contains(Migrate.class.getSimpleName())) return source;
        CompilationUnit unit = BotParser.syntax(source);
        ASTRewrite rewrite = ASTRewrite.create(unit.getAST());
        int rules = 0;
        int removed = 0;
        for (Object each : unit.types()) {
            if (!(each instanceof TypeDeclaration type)) continue;
            boolean group = BotAnnotation.PARAM.on(type) != null;
            ListRewrite members = rewrite.getListRewrite(type, TypeDeclaration.BODY_DECLARATIONS_PROPERTY);
            for (MethodDeclaration method : type.getMethods()) {
                Annotation mark = BotAnnotation.MIGRATE.on(method);
                if (mark == null) continue;
                rules++;
                if (group && mark instanceof SingleMemberAnnotation single
                        && single.getValue() instanceof TypeLiteral owner
                        && owner.getType() instanceof SimpleType named && named.getName().isSimpleName()
                        && ((SimpleName) named.getName()).getIdentifier().equals(type.getName().getIdentifier())
                        && Modifier.isStatic(method.getModifiers()) && method.parameters().size() == 1) {
                    members.remove(method, null);
                    removed++;
                }
            }
        }
        if (removed == 0) return source;
        if (removed == rules) {
            for (Object each : unit.imports()) {
                ImportDeclaration imported = (ImportDeclaration) each;
                if (imported.getName().getFullyQualifiedName().equals(Migrate.class.getCanonicalName())) {
                    rewrite.getListRewrite(unit, CompilationUnit.IMPORTS_PROPERTY).remove(imported, null);
                }
            }
        }
        return AstRewriteHelper.applyRewrite(rewrite, source);
    }

    /** {@code source} with {@code constants} added to the marker {@code name}'s {@code Id}, those it has kept. */
    public static String withConstants(String source, String name, List<String> constants) {
        CompilationUnit unit = BotParser.syntax(source);
        EnumDeclaration id = idOf(unit, name);
        if (id == null) return source;
        Set<String> there = constants(source, name);
        AST ast = unit.getAST();
        ASTRewrite rewrite = ASTRewrite.create(ast);
        ListRewrite list = rewrite.getListRewrite(id, EnumDeclaration.ENUM_CONSTANTS_PROPERTY);
        boolean added = false;
        for (String constant : constants) {
            if (!there.add(constant)) continue;
            EnumConstantDeclaration declared = ast.newEnumConstantDeclaration();
            declared.setName(ast.newSimpleName(constant));
            list.insertLast(declared, null);
            added = true;
        }
        if (!added) return source;
        return SourceFormatter.formatChanged(JavaLevel.of(ast), source, AstRewriteHelper.applyRewrite(rewrite, source));
    }

    /**
     * {@code source} with the marker {@code name}'s constant {@code from} called {@code to}, and the rule that says so
     * ({@code @Migrate(value = Id.class, kind = FIELD) static Id FROM() { return Id.TO; }} in {@code Id}), which the
     * values of this computer follow. Unchanged when there is no constant {@code from}, or {@code to} is taken.
     */
    @SuppressWarnings("unchecked")
    public static String renamedConstant(String source, String name, String from, String to) {
        CompilationUnit unit = BotParser.syntax(source);
        EnumDeclaration id = idOf(unit, name);
        Set<String> there = constants(source, name);
        if (id == null || !there.contains(from) || there.contains(to)) return source;
        AST ast = unit.getAST();
        ASTRewrite rewrite = ASTRewrite.create(ast);
        for (Object each : id.enumConstants()) {
            EnumConstantDeclaration constant = (EnumConstantDeclaration) each;
            if (constant.getName().getIdentifier().equals(from)) {
                rewrite.set(constant, EnumConstantDeclaration.NAME_PROPERTY, ast.newSimpleName(to), null);
            }
        }
        // A rule left by an earlier rename that ends at from now ends at to; one of from's own name is replaced.
        ListRewrite members = rewrite.getListRewrite(id, EnumDeclaration.BODY_DECLARATIONS_PROPERTY);
        for (Object each : id.bodyDeclarations()) {
            if (!(each instanceof MethodDeclaration rule) || ruleTarget(rule).isEmpty()) continue;
            String ruleName = rule.getName().getIdentifier();
            if (ruleName.equals(from) || ruleName.equals(to)) {
                members.remove(rule, null);
            } else if (ruleTarget(rule).get().equals(from)) {
                ReturnStatement returned = (ReturnStatement) rule.getBody().statements().getFirst();
                rewrite.replace(returned.getExpression(), ast.newName(ID + "." + to), null);
            }
        }
        members.insertLast(rule(ast, from, to), null);
        String renamed = SourceFormatter.formatChanged(JavaLevel.of(ast), source,
                AstRewriteHelper.applyRewrite(rewrite, source));
        CompilationUnit reparsed = BotParser.syntax(renamed);
        ASTRewrite importing = ASTRewrite.create(reparsed.getAST());
        JavaParameterEdits.addImports(reparsed, importing, List.of(Migrate.class.getCanonicalName()));
        return AstRewriteHelper.applyRewrite(importing, renamed);
    }

    /**
     * {@code source} with the parameter {@code method} of {@code group} marked {@code @Name(Name.Id.CONSTANT)}, the
     * marker {@code canonical} imported unless it is in the group's package. Unchanged when there is no such method.
     */
    public static String marked(String source, String group, String method, String canonical, String constant) {
        CompilationUnit unit = BotParser.syntax(source);
        MethodDeclaration declared = methodOf(unit, group, method);
        if (declared == null) return source;
        AST ast = unit.getAST();
        String simple = canonical.substring(canonical.lastIndexOf('.') + 1);
        SingleMemberAnnotation mark = single(ast, simple, ast.newName(simple + "." + ID + "." + constant));
        ASTRewrite rewrite = ASTRewrite.create(ast);
        ListRewrite modifiers = rewrite.getListRewrite(declared, MethodDeclaration.MODIFIERS2_PROPERTY);
        ASTNode firstPlain = null;
        for (Object modifier : declared.modifiers()) {
            if (modifier instanceof Modifier plain) {
                firstPlain = plain;
                break;
            }
        }
        if (firstPlain != null) modifiers.insertBefore(mark, firstPlain, null);
        else modifiers.insertLast(mark, null);
        String pkg = unit.getPackage() == null ? "" : unit.getPackage().getName().getFullyQualifiedName();
        if (!canonical.equals(pkg + "." + simple)) {
            JavaParameterEdits.addImports(unit, rewrite, List.of(canonical));
        }
        return AstRewriteHelper.applyRewrite(rewrite, source);
    }

    /** {@code source} with every mark of the marker {@code name} naming {@code from} naming {@code to}. */
    public static String remarked(String source, String name, String from, String to) {
        CompilationUnit unit = BotParser.syntax(source);
        ASTRewrite rewrite = ASTRewrite.create(unit.getAST());
        boolean[] changed = {false};
        unit.accept(new ASTVisitor() {
            @Override
            public boolean visit(SingleMemberAnnotation annotation) {
                if (named(annotation, name) && annotation.getValue() instanceof QualifiedName value
                        && value.getName().getIdentifier().equals(from)) {
                    rewrite.set(value, QualifiedName.NAME_PROPERTY, unit.getAST().newSimpleName(to), null);
                    changed[0] = true;
                }
                return false;
            }
        });
        return changed[0] ? AstRewriteHelper.applyRewrite(rewrite, source) : source;
    }

    /** Whether {@code method} is a rename rule of a marker's {@code Id} ({@link #renamedConstant}). */
    public static boolean isIdRule(MethodDeclaration method) {
        return method.getParent() instanceof EnumDeclaration id && id.getName().getIdentifier().equals(ID)
                && id.getParent() instanceof AnnotationTypeDeclaration marker && isMarker(marker)
                && ruleTarget(method).isPresent();
    }

    /** Whether {@code annotation} is the marker {@code name}, spelled simply or qualified. */
    static boolean named(Annotation annotation, String name) {
        Name type = annotation.getTypeName();
        String spelled = type.getFullyQualifiedName();
        return spelled.equals(name) || spelled.endsWith("." + name);
    }

    private static boolean isMarker(AnnotationTypeDeclaration type) {
        for (Object modifier : type.modifiers()) {
            if (modifier instanceof Annotation annotation
                    && SourceNames.refersTo(annotation.getTypeName(), ParamIds.MARKER)) {
                return true;
            }
        }
        return false;
    }

    private static EnumDeclaration idOf(CompilationUnit unit, String name) {
        for (Object each : unit.types()) {
            if (!(each instanceof AnnotationTypeDeclaration type) || !type.getName().getIdentifier().equals(name)) {
                continue;
            }
            for (Object member : type.bodyDeclarations()) {
                if (member instanceof EnumDeclaration id && id.getName().getIdentifier().equals(ID)) return id;
            }
        }
        return null;
    }

    private static MethodDeclaration methodOf(CompilationUnit unit, String group, String method) {
        for (Object each : unit.types()) {
            if (!(each instanceof TypeDeclaration type) || !type.getName().getIdentifier().equals(group)) continue;
            for (MethodDeclaration declared : type.getMethods()) {
                if (declared.getName().getIdentifier().equals(method) && declared.parameters().isEmpty()
                        && !Modifier.isStatic(declared.getModifiers())) {
                    return declared;
                }
            }
        }
        return null;
    }

    /** The constant a rename rule of {@code Id} returns, {@code return Id.TO;}; empty for any other method. */
    private static Optional<String> ruleTarget(MethodDeclaration method) {
        boolean ruled = false;
        for (Object modifier : method.modifiers()) {
            if (modifier instanceof Annotation annotation
                    && SourceNames.refersTo(annotation.getTypeName(), Migrate.class.getCanonicalName())) {
                ruled = true;
            }
        }
        Block body = method.getBody();
        if (!ruled || body == null || body.statements().size() != 1
                || !(body.statements().getFirst() instanceof ReturnStatement returned)) {
            return Optional.empty();
        }
        return switch (returned.getExpression()) {
            case QualifiedName qualified -> Optional.of(qualified.getName().getIdentifier());
            case SimpleName simple -> Optional.of(simple.getIdentifier());
            case null, default -> Optional.empty();
        };
    }

    /** {@code @Migrate(value = Id.class, kind = Migrate.Kind.FIELD) static Id FROM() { return Id.TO; }}. */
    @SuppressWarnings("unchecked")
    private static MethodDeclaration rule(AST ast, String from, String to) {
        String migrate = Migrate.class.getSimpleName();
        NormalAnnotation mark = ast.newNormalAnnotation();
        mark.setTypeName(ast.newSimpleName(migrate));
        MemberValuePair value = ast.newMemberValuePair();
        value.setName(ast.newSimpleName("value"));
        TypeLiteral literal = ast.newTypeLiteral();
        literal.setType(ast.newSimpleType(ast.newSimpleName(ID)));
        value.setValue(literal);
        MemberValuePair kind = ast.newMemberValuePair();
        kind.setName(ast.newSimpleName("kind"));
        kind.setValue(ast.newName(migrate + "." + Migrate.Kind.class.getSimpleName() + "." + Migrate.Kind.FIELD.name()));
        mark.values().add(value);
        mark.values().add(kind);
        MethodDeclaration rule = ast.newMethodDeclaration();
        rule.modifiers().add(mark);
        rule.modifiers().add(ast.newModifier(Modifier.ModifierKeyword.STATIC_KEYWORD));
        rule.setReturnType2(ast.newSimpleType(ast.newSimpleName(ID)));
        rule.setName(ast.newSimpleName(from));
        Block body = ast.newBlock();
        ReturnStatement returned = ast.newReturnStatement();
        returned.setExpression(ast.newName(ID + "." + to));
        body.statements().add(returned);
        rule.setBody(body);
        return rule;
    }

    private static SingleMemberAnnotation single(AST ast, String type, Expression value) {
        SingleMemberAnnotation annotation = ast.newSingleMemberAnnotation();
        annotation.setTypeName(ast.newName(type));
        annotation.setValue(value);
        return annotation;
    }

    /** The simple names of the types {@code unit} declares, imports or marks with: names a new marker must avoid. */
    static Set<String> namesIn(CompilationUnit unit) {
        Set<String> out = new LinkedHashSet<>();
        for (Object each : unit.imports()) {
            String imported = ((ImportDeclaration) each).getName().getFullyQualifiedName();
            out.add(imported.substring(imported.lastIndexOf('.') + 1));
        }
        for (Object each : unit.types()) out.add(((AbstractTypeDeclaration) each).getName().getIdentifier());
        return out;
    }
}

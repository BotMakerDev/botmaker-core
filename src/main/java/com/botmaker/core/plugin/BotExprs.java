// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.bot.params.Params;
import com.botmaker.core.project.managed.ManagedConstants;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.java.grammar.BotNames;
import com.botmaker.java.grammar.ImportNodes;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.SourceNames;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.ValueTypes;
import com.botmaker.java.grammar.chains.StandIns;
import com.botmaker.java.grammar.expr.HostExpr;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.value.Expr;

import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumConstantDeclaration;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.PrimitiveType;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ExpressionMethodReference;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodReference;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.ParenthesizedExpression;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.SimpleType;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.TypeLiteral;
import org.eclipse.jdt.core.dom.TypeMethodReference;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The bot's own names as a plugin's {@link Expr} sees them (plan {@code 2026-12-13-plugin-expressions.md} phase 3):
 * its constants and its parameters and facts, each an {@code Expr} a picker offers and an editor passes as an
 * argument, so the bot keeps naming them; and the {@link BotNames} that reads a written {@code Farm::name} back as a
 * parameter.
 */
public final class BotExprs {

    private BotExprs() {}

    /** {@code constants}' names, knowing {@code parameters} too: a {@code Farm::name} naming one is a parameter. */
    public static BotNames names(ManagedConstants.Lookup constants, List<JavaParameter> parameters) {
        List<JavaParameter> groups = parameters == null ? List.of()
                : parameters.stream().filter(JavaParameter::group).toList();
        if (groups.isEmpty()) return constants;
        return new BotNames() {
            @Override
            public Optional<Object> named(QualifiedName written) {
                return constants.named(written);
            }

            @Override
            public Optional<Object> type(TypeLiteral written) {
                return constants.type(written);
            }

            @Override
            public boolean parameter(MethodReference written) {
                return written instanceof ExpressionMethodReference reference
                        // A group is written imported, by its simple name; a qualified owner is some other class.
                        && reference.getExpression() instanceof SimpleName owner
                        && groups.stream().anyMatch(p -> p.name().equals(reference.getName().getIdentifier())
                        && p.className().equals(owner.getIdentifier()));
            }

            @Override
            public Optional<JavaValue> spell(Object value) {
                return constants.spell(value);
            }
        };
    }

    /** The bot's constants whose value is a {@code type}, each labelled {@code Pictures.OK}, its import carried. */
    public static <T> List<Expr<T>> constants(Class<T> type, ManagedConstants.Lookup lookup) {
        if (type == null) return List.of();
        List<Expr<T>> out = new ArrayList<>();
        for (ManagedConstants.Constant constant : lookup.constants()) {
            constant(type, constant, lookup).ifPresent(out::add);
        }
        return List.copyOf(out);
    }

    /** {@code constant} as an expression naming it, labelled {@code Pictures.OK}; empty when it holds no {@code type}. */
    public static <T> Optional<Expr<T>> constant(Class<T> type, ManagedConstants.Constant constant,
                                                 ManagedConstants.Lookup lookup) {
        if (type == null || constant.isGroup()) return Optional.empty();
        Optional<Object> value = quietly(() -> constant.value(lookup.grammar(), lookup));
        if (value.filter(v -> box(type).isInstance(v)).isEmpty()) return Optional.empty();
        JavaValue reference = ManagedConstants.Lookup.reference(constant);
        String label = constant.simpleOwner() + "." + constant.field();
        return Optional.of(HostExpr.written(type, new HostExpr.Constant(label, reference.node(), reference.imports()),
                () -> value));
    }

    /**
     * The bot's parameters and facts of {@code type}, each {@code Farm::name} labelled {@code Farm › name}, its group's
     * import carried. Their values never cross: {@link Expr#value()} of one is {@link Expr.Unreadable}. Asked as a
     * {@link Params.Of}, every parameter fits, as the reference it is, and reads as its stand-in (2026-12-14): an edit
     * still made of values (a readout's fact) holds it.
     */
    public static <T> List<Expr<T>> parameters(Class<T> type, BotIndex index, List<JavaParameter> parameters) {
        if (type == null || parameters == null) return List.of();
        Map<Path, String> packages = index == null ? Map.of() : index.read(units -> {
            Map<Path, String> found = new HashMap<>();
            units.forEach((file, unit) -> found.put(file, packageOf(unit)));
            return found;
        });
        List<Expr<T>> out = new ArrayList<>();
        for (JavaParameter parameter : parameters) {
            boolean asReference = type == Params.Of.class;
            if (!parameter.group() || !asReference && !fits(type, parameter.form())) continue;
            AST ast = JavaLevel.LATEST.newAst();
            ExpressionMethodReference reference = ast.newExpressionMethodReference();
            reference.setExpression(ast.newSimpleName(parameter.className()));
            reference.setName(ast.newSimpleName(parameter.name()));
            String pkg = packages.getOrDefault(parameter.file(), "");
            List<Name> imports = pkg.isEmpty() ? List.of()
                    : List.of(ast.newQualifiedName(ast.newName(pkg), ast.newSimpleName(parameter.className())));
            out.add(HostExpr.written(type, new HostExpr.Parameter(parameter.className() + " › " + parameter.name(),
                    reference, imports), asReference ? standIn(type, reference.toString()) : Optional::empty));
        }
        return List.copyOf(out);
    }

    /**
     * The bot's method {@code typed} names, {@code Puzzles::solve} or {@code Shapes.Account::email}, as a method
     * reference of the functional type {@code type}, labelled as typed and its outer class imported: the method found
     * in the bot's own source by its class's nesting and its name, a record's component counted as its accessor, and
     * fitting {@code type}'s one abstract method by its arguments (an instance method's receiver counted). Its value is
     * the reader's stand-in of {@code type}, as a reference read off the bot.
     */
    public static <F> Optional<Expr<F>> reference(Class<F> type, BotIndex index, String typed) {
        return reference(type, index, path -> List.of(), typed);
    }

    /**
     * As {@link #reference(Class, BotIndex, String)}, and, when the bot declares no such class, a public method of the
     * one class {@code pluginClasses} answers for the owner's path, {@code [Account]}: a plugin's own, {@code
     * Account::login}, written so with its top class imported. Two classes answering: none, no guess.
     */
    public static <F> Optional<Expr<F>> reference(Class<F> type, BotIndex index,
                                                   Function<List<String>, List<Class<?>>> pluginClasses,
                                                   String typed) {
        if (type == null || index == null || typed == null || typed.isBlank()) return Optional.empty();
        Expression parsed;
        try {
            parsed = SourceParser.expression(JavaLevel.LATEST, typed.strip());
        } catch (RuntimeException unparsed) {
            return Optional.empty();
        }
        if (type == Enum.class) return enumConstant(type, index, parsed, typed.strip());
        List<String> owner;
        String name;
        switch (parsed) {
            case ExpressionMethodReference reference when reference.getExpression() instanceof Name named -> {
                owner = segments(named);
                name = reference.getName().getIdentifier();
            }
            case TypeMethodReference reference when reference.getType() instanceof SimpleType simple -> {
                owner = segments(simple.getName());
                name = reference.getName().getIdentifier();
            }
            case null, default -> {
                return Optional.empty();
            }
        }
        return method(type, index, pluginClasses, owner, name, typed.strip(), parsed);
    }

    /**
     * The component {@code component} of the bot's record {@code record}, nested in the class {@code holder}
     * ({@code Shapes}): its accessor as a method reference of {@code type}, {@code Shapes.RecentApp::name}, found as
     * {@link #reference(Class, BotIndex, String)} finds one, by the names the record was declared with.
     */
    public static <F> Optional<Expr<F>> component(Class<F> type, BotIndex index, String holder, String record,
                                                  String component) {
        if (type == null || index == null || holder == null || record == null || component == null) {
            return Optional.empty();
        }
        List<String> owner = List.of(holder, record);
        AST ast = JavaLevel.LATEST.newAst();
        ExpressionMethodReference node = ast.newExpressionMethodReference();
        node.setExpression(ast.newName(owner.toArray(String[]::new)));
        node.setName(ast.newSimpleName(component));
        return method(type, index, path -> List.of(), owner, component, node.toString(), node);
    }

    /** The bot's method {@code name} of the class nested as {@code owner}, else a plugin's, as {@code node} writes it. */
    private static <F> Optional<Expr<F>> method(Class<F> type, BotIndex index,
                                                Function<List<String>, List<Class<?>>> pluginClasses,
                                                List<String> owner, String name, String label, Expression parsed) {
        int wanted = abstractArity(type);
        if (wanted < 0) return Optional.empty();
        boolean answers = answersValue(type);
        // Two classes of one name in different packages: no guess which the user meant.
        Optional<String> found = index.read(units -> {
            List<String> owners = new ArrayList<>();
            for (CompilationUnit unit : units.values()) {
                for (Object top : unit.types()) {
                    AbstractTypeDeclaration declared = nested((AbstractTypeDeclaration) top, owner);
                    if (declared == null || !declares(declared, name, wanted, answers)) continue;
                    String pkg = packageOf(unit);
                    String outer = ((AbstractTypeDeclaration) top).getName().getIdentifier();
                    owners.add(pkg.isEmpty() ? "" : pkg + "." + outer);
                }
            }
            return owners.size() == 1 ? Optional.of(owners.getFirst()) : Optional.<String>empty();
        });
        if (found.isEmpty()) {
            List<Class<?>> owners = pluginClasses.apply(owner);
            // Its value names the class in full, so a value written back imports it.
            return (owners.size() == 1 ? Optional.<Class<?>>of(owners.getFirst()) : Optional.<Class<?>>empty())
                    .filter(owning -> declares(owning, name, wanted, answers))
                    .map(owning -> HostExpr.written(type, new HostExpr.MethodRef(label, referenceTo(owning, name),
                            ImportNodes.of(JavaLevel.LATEST.newAst(), top(owning)).stream().toList()),
                            standIn(type, owning.getCanonicalName() + "::" + name)));
        }
        Expression node = JavaLevel.copy(JavaLevel.LATEST.newAst(), parsed);
        List<Name> imports = found.get().isEmpty() ? List.of() : List.of(node.getAST().newName(found.get()));
        return Optional.of(HostExpr.written(type, new HostExpr.MethodRef(label, node, imports), standIn(type, label)));
    }

    /**
     * The constant of the open set {@code id} that {@code named} names, spelled as {@code PluginValues.Member} reads it
     * ({@code HOME.market}, {@code ORE}), off its node, never its label: a field by the constant owning it, resolved as
     * javac would ({@link ManagedConstants.Lookup#member(String, Expression)}); one of {@code classes}, the constants
     * holding a nested class's instance ({@code HOME}, {@code Screens.HOME}), by its name in the class carrying the set.
     * Empty for any other expression.
     */
    public static Optional<String> member(ManagedConstants.Lookup lookup, String id, List<String> classes,
                                          Expr<?> named) {
        if (!(named instanceof HostExpr<?> host) || !(host.part() instanceof HostExpr.Constant constant)) {
            return Optional.empty();
        }
        Expression node = constant.node();
        while (node instanceof ParenthesizedExpression inner) node = inner.getExpression();
        if (!(node instanceof Name name)) return Optional.empty();
        Optional<String> field = lookup.member(id, name).map(ManagedConstants.Constant::memberName);
        if (field.isPresent()) return field;
        String last = name instanceof QualifiedName qualified ? qualified.getName().getIdentifier()
                : ((SimpleName) name).getIdentifier();
        if (!classes.contains(last)) return Optional.empty();
        if (name instanceof QualifiedName qualified) {
            Optional<String> carrier = lookup.constants().stream().filter(c -> id.equals(c.set()))
                    .map(ManagedConstants.Constant::topLevel).findFirst();
            if (carrier.isEmpty() || !SourceNames.refersTo(qualified.getQualifier(), carrier.get())) {
                return Optional.empty();
            }
        }
        return Optional.of(last);
    }

    /** The class nesting and the name a method reference names, {@code [Progress]} and {@code gold}. */
    public record Named(List<String> owner, String name) {
        public Named {
            owner = List.copyOf(owner);
        }
    }

    /**
     * What {@code expr} names when the host gave it as a method reference or a parameter: read off its node, never off
     * its label. Empty for any other expression.
     */
    public static Optional<Named> named(Expr<?> expr) {
        if (!(expr instanceof HostExpr<?> host)) return Optional.empty();
        Expression node = switch (host.part()) {
            case HostExpr.MethodRef reference -> reference.node();
            case HostExpr.Parameter parameter -> parameter.node();
            default -> null;
        };
        return switch (node) {
            case ExpressionMethodReference reference when reference.getExpression() instanceof Name owner ->
                    Optional.of(new Named(segments(owner), reference.getName().getIdentifier()));
            case TypeMethodReference reference when reference.getType() instanceof SimpleType simple ->
                    Optional.of(new Named(segments(simple.getName()), reference.getName().getIdentifier()));
            case null, default -> Optional.empty();
        };
    }

    /** The reader's stand-in of {@code type} for {@code source}, as a reference read off the bot reads. */
    private static Supplier<Optional<Object>> standIn(Class<?> type, String source) {
        return () -> StandIns.can(type) ? Optional.of(StandIns.of(type, source)) : Optional.empty();
    }

    /** Whether {@code owner} has a public method {@code name} taking {@code wanted} arguments as a reference. */
    private static boolean declares(Class<?> owner, String name, int wanted, boolean answers) {
        for (Class<?> at = owner; at != null; at = at.getEnclosingClass()) {
            if (!Modifier.isPublic(at.getModifiers())) return false;
        }
        for (Method method : owner.getMethods()) {
            if (!method.getName().equals(name) || answers && method.getReturnType() == void.class) continue;
            int takes = method.getParameterCount();
            if (Modifier.isStatic(method.getModifiers()) ? takes == wanted : takes + 1 == wanted) return true;
        }
        return false;
    }

    /** {@code Account::login}: {@code owner} named from its top class, which the bot imports. */
    private static Expression referenceTo(Class<?> owner, String name) {
        List<String> path = new ArrayList<>();
        for (Class<?> at = owner; at != null; at = at.getEnclosingClass()) path.addFirst(at.getSimpleName());
        AST ast = JavaLevel.LATEST.newAst();
        ExpressionMethodReference reference = ast.newExpressionMethodReference();
        reference.setExpression(ast.newName(path.toArray(String[]::new)));
        reference.setName(ast.newSimpleName(name));
        return reference;
    }

    private static Class<?> top(Class<?> type) {
        Class<?> at = type;
        while (at.getEnclosingClass() != null) at = at.getEnclosingClass();
        return at;
    }

    /** {@code TwoStepWay.SMS_CODE}: a constant of one of the bot's enums, found by its enum's nesting and its name. */
    private static <F> Optional<Expr<F>> enumConstant(Class<F> type, BotIndex index, Expression parsed, String typed) {
        if (!(parsed instanceof QualifiedName qualified)) return Optional.empty();
        List<String> owner = segments(qualified.getQualifier());
        String name = qualified.getName().getIdentifier();
        Optional<String> found = index.read(units -> {
            List<String> owners = new ArrayList<>();
            for (CompilationUnit unit : units.values()) {
                for (Object top : unit.types()) {
                    if (!(nested((AbstractTypeDeclaration) top, owner) instanceof EnumDeclaration declared)) continue;
                    boolean has = declared.enumConstants().stream()
                            .anyMatch(c -> ((EnumConstantDeclaration) c).getName().getIdentifier().equals(name));
                    if (!has) continue;
                    String pkg = packageOf(unit);
                    String outer = ((AbstractTypeDeclaration) top).getName().getIdentifier();
                    owners.add(pkg.isEmpty() ? "" : pkg + "." + outer);
                }
            }
            return owners.size() == 1 ? Optional.of(owners.getFirst()) : Optional.<String>empty();
        });
        if (found.isEmpty()) return Optional.empty();
        Expression node = JavaLevel.copy(JavaLevel.LATEST.newAst(), parsed);
        List<Name> imports = found.get().isEmpty() ? List.of() : List.of(node.getAST().newName(found.get()));
        return Optional.of(HostExpr.written(type, new HostExpr.Constant(typed, node, imports), Optional::empty));
    }

    /** The parameter count of {@code type}'s one abstract method; -1 when it is no functional interface. */
    private static int abstractArity(Class<?> type) {
        if (!type.isInterface()) return -1;
        int arity = -1;
        for (Method method : type.getMethods()) {
            if (!Modifier.isAbstract(method.getModifiers()) || objectMethod(method)) continue;
            if (arity >= 0) return -1;
            arity = method.getParameterCount();
        }
        return arity;
    }

    private static boolean objectMethod(Method method) {
        try {
            Object.class.getMethod(method.getName(), method.getParameterTypes());
            return true;
        } catch (NoSuchMethodException none) {
            return false;
        }
    }

    private static List<String> segments(Name name) {
        List<String> out = new ArrayList<>();
        Name at = name;
        while (at instanceof QualifiedName qualified) {
            out.addFirst(qualified.getName().getIdentifier());
            at = qualified.getQualifier();
        }
        out.addFirst(((SimpleName) at).getIdentifier());
        return out;
    }

    /** The type {@code path} names from {@code top}, {@code [Shapes, Account]}; null when it is no such nesting. */
    private static AbstractTypeDeclaration nested(AbstractTypeDeclaration top, List<String> path) {
        if (!top.getName().getIdentifier().equals(path.getFirst())) return null;
        AbstractTypeDeclaration at = top;
        for (String part : path.subList(1, path.size())) {
            AbstractTypeDeclaration next = null;
            for (Object member : at.bodyDeclarations()) {
                if (member instanceof AbstractTypeDeclaration inner && inner.getName().getIdentifier().equals(part)) {
                    next = inner;
                }
            }
            if (next == null) return null;
            at = next;
        }
        return at;
    }

    /**
     * Whether {@code type} declares a method {@code name} taking {@code wanted} arguments as a reference: a static one
     * all of them, an instance one all but its receiver; a record's component is an instance method of none.
     */
    private static boolean declares(AbstractTypeDeclaration type, String name, int wanted, boolean answers) {
        if (type instanceof RecordDeclaration record && wanted == 1 && answers) {
            for (Object component : record.recordComponents()) {
                if (((SingleVariableDeclaration) component).getName().getIdentifier().equals(name)) return true;
            }
        }
        for (Object member : type.bodyDeclarations()) {
            if (!(member instanceof MethodDeclaration method) || method.isConstructor()
                    || !method.getName().getIdentifier().equals(name)) continue;
            // JDT's own flags: a name clash with reflection's Modifier, which abstractArity reads.
            boolean isStatic = org.eclipse.jdt.core.dom.Modifier.isStatic(method.getModifiers());
            int takes = method.parameters().size();
            boolean returnsVoid = method.getReturnType2() instanceof PrimitiveType primitive
                    && primitive.getPrimitiveTypeCode() == PrimitiveType.VOID;
            if (answers && returnsVoid) continue;
            if (isStatic ? takes == wanted : takes + 1 == wanted) return true;
        }
        return false;
    }

    /** Whether {@code type}'s one abstract method answers a value, so a void method cannot stand for it. */
    private static boolean answersValue(Class<?> type) {
        for (Method method : type.getMethods()) {
            if (Modifier.isAbstract(method.getModifiers()) && !objectMethod(method)) {
                return method.getReturnType() != void.class;
            }
        }
        return false;
    }

    private static boolean fits(Class<?> type, Type form) {
        Class<?> raw = switch (form) {
            case Class<?> cls -> cls;
            case ValueTypes.Parameterized parameterized -> parameterized.raw();
            case null, default -> null;
        };
        return raw != null && box(type).isAssignableFrom(box(raw));
    }

    private static String packageOf(CompilationUnit unit) {
        return unit.getPackage() == null ? "" : unit.getPackage().getName().getFullyQualifiedName();
    }

    private static Class<?> box(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == boolean.class) return Boolean.class;
        if (type == char.class) return Character.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        return Void.class;
    }

    private static Optional<Object> quietly(Supplier<Optional<Object>> read) {
        try {
            return read.get();
        } catch (RuntimeException | LinkageError unread) {
            return Optional.empty();
        }
    }
}

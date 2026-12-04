// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.MethodBuilder;
import java.lang.classfile.MethodElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.reflect.AccessFlag;
import java.security.ProtectionDomain;

/**
 * Instruments every parameter of a {@code @Param} group once, whatever the run is bound to (spec
 * {@code 2026-12-04-per-run-values-design.md}): each parameter method first asks {@link ParamServe} whether the run
 * binds it and returns the decoded value if so, else runs its own body, which is the declaration's default. One advice
 * for every parameter, never a value in it, so no class is rewritten for a value.
 *
 * <p>A parameter is a method with no argument and a result, in a class marked {@code @Param}; a class that cannot be
 * rewritten stops the run as it loads, like {@link PooledMethods}, because a run on the body's value would hold one
 * value and use another.
 */
public final class ParamAdvice implements ClassFileTransformer {

    private static final String PARAM = "Lcom/botmaker/bot/params/Param;";
    private static final ClassDesc SERVE = ClassDesc.of(ParamServe.class.getName());
    private static final MethodTypeDesc BOUND = MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_String,
            ConstantDescs.CD_String);
    private static final MethodTypeDesc VALUE = MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_String,
            ConstantDescs.CD_String);

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> redefined, ProtectionDomain domain,
                            byte[] bytes) {
        if (redefined != null || className == null || bytes == null) return null;
        try {
            return instrument(bytes, loader);
        } catch (RuntimeException | LinkageError e) {
            if (!markedAsGroup(bytes)) return null;
            System.err.println("[BotMaker] this run stopped: " + className.replace('/', '.')
                    + " could not take the values it was given: " + e);
            System.err.flush();
            Runtime.getRuntime().halt(RunAgent.STOPPED);
            return null;
        }
    }

    /** {@code bytes} with every parameter method asking {@link ParamServe} first; {@code null} for a class that is not a group. */
    byte[] instrument(byte[] bytes, ClassLoader loader) {
        if (!markedAsGroup(bytes)) return null;
        ClassLoader resolving = loader == null ? ClassLoader.getSystemClassLoader() : loader;
        ClassFile files = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                ClassHierarchyResolver.ofResourceParsing(resolving).orElse(ClassHierarchyResolver.defaultResolver())));
        ClassModel model = files.parse(bytes);
        String owner = model.thisClass().asInternalName().replace('/', '.');
        ClassTransform advised = ClassTransform.transformingMethods(ParamAdvice::isParameter,
                (MethodBuilder builder, MethodElement element) -> {
                    if (element instanceof CodeModel code) {
                        MethodModel method = code.parent().orElseThrow();
                        builder.transformCode(code, prologue(owner, method.methodName().stringValue(),
                                MethodTypeDesc.ofDescriptor(method.methodType().stringValue()).returnType()));
                    } else {
                        builder.with(element);
                    }
                });
        return files.transformClass(model, advised);
    }

    /** Whether a class is a parameter group: marked {@code @Param}. */
    static boolean markedAsGroup(byte[] bytes) {
        ClassModel model = ClassFile.of().parse(bytes);
        return model.findAttribute(Attributes.runtimeVisibleAnnotations())
                .map(ParamAdvice::hasParam).orElse(false);
    }

    private static boolean hasParam(RuntimeVisibleAnnotationsAttribute annotations) {
        return annotations.annotations().stream().anyMatch(a -> a.className().equalsString(PARAM));
    }

    private static boolean isParameter(MethodModel method) {
        if (method.code().isEmpty()) return false;
        if (method.flags().has(AccessFlag.SYNTHETIC) || method.flags().has(AccessFlag.BRIDGE)) return false;
        String name = method.methodName().stringValue();
        if (name.startsWith("<")) return false;
        MethodTypeDesc type = MethodTypeDesc.ofDescriptor(method.methodType().stringValue());
        return type.parameterCount() == 0 && !type.returnType().equals(ConstantDescs.CD_void);
    }

    /** {@code if (ParamServe.bound(owner, name)) return (T) ParamServe.value(owner, name);} before the body. */
    private static CodeTransform prologue(String owner, String name, ClassDesc returned) {
        return new CodeTransform() {
            @Override
            public void atStart(CodeBuilder code) {
                Label original = code.newLabel();
                code.ldc(owner);
                code.ldc(name);
                code.invokestatic(SERVE, "bound", BOUND);
                code.ifeq(original);
                code.ldc(owner);
                code.ldc(name);
                code.invokestatic(SERVE, "value", VALUE);
                if (returned.isPrimitive()) {
                    TypeKind kind = TypeKind.from(returned);
                    ClassDesc box = PooledMethods.box(kind);
                    code.checkcast(box);
                    code.invokevirtual(box, PooledMethods.primitiveName(kind) + "Value", MethodTypeDesc.of(returned));
                    code.return_(kind);
                } else {
                    code.checkcast(returned);
                    code.areturn();
                }
                code.labelBinding(original);
            }

            @Override
            public void accept(CodeBuilder code, CodeElement element) {
                code.with(element);
            }
        };
    }
}

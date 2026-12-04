// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.params.RunValues;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParamAdviceTest {

    private static final String OWNER = ParamGroupFixture.class.getName();

    /** Reads the few literals the fixture uses, standing in for the bot's plugins. */
    private static final BiFunction<Type, String, Optional<Object>> LITERALS = (type, java) -> {
        if (type == int.class) return Optional.of(Integer.parseInt(java));
        if (type == long.class) return Optional.of(Long.parseLong(java.replace("L", "")));
        if (type == String.class) return Optional.of(java.replace("\"", ""));
        return Optional.empty();
    };

    @AfterEach
    void serveNothing() {
        ParamServe.clear();
    }

    private static Class<?> instrumented() throws Exception {
        byte[] bytes = new ParamAdvice().instrument(bytes(OWNER), ParamAdviceTest.class.getClassLoader());
        return new OneClass(OWNER, bytes).loadClass(OWNER);
    }

    @Test
    void methodReturnsMapValueSourceUntouched() throws Exception {
        ParamServe.install(Map.of(OWNER + "#battles", "7", OWNER + "#account", "\"acct1\"", OWNER + "#gold", "9L"),
                LITERALS);
        Class<?> type = instrumented();
        assertEquals(7, type.getMethod("battles").invoke(null));
        assertEquals("acct1", type.getMethod("account").invoke(type.getConstructor().newInstance()));
        assertEquals(9L, type.getMethod("gold").invoke(null));
    }

    @Test
    void noEntryRunsOriginalBody() throws Exception {
        ParamServe.install(Map.of(OWNER + "#battles", "7"), LITERALS);
        Class<?> type = instrumented();
        assertEquals(1L, type.getMethod("gold").invoke(null));
        assertEquals("default", type.getMethod("account").invoke(type.getConstructor().newInstance()));
    }

    @Test
    void unreadableEntryFailsNamingKeyNotValue() throws Exception {
        ParamServe.install(Map.of(OWNER + "#names", "secret-list-text"), LITERALS);
        InvocationTargetException failed = assertThrows(InvocationTargetException.class,
                () -> instrumented().getMethod("names").invoke(null));
        String why = failed.getCause().getMessage();
        assertTrue(why.contains(OWNER + "#names"), why);
        assertTrue(!why.contains("secret-list-text"), why);
    }

    @Test
    void aClassThatIsNotAGroupIsLeftAlone() throws IOException {
        assertNull(new ParamAdvice().instrument(bytes(ParamGroupFixture.Plain.class.getName()),
                ParamAdviceTest.class.getClassLoader()));
    }

    @Test
    void fileOfRunValuesIsServed(@TempDir Path dir) throws Exception {
        RunValues values = RunValues.of(Map.of(RunValues.BOT,
                Map.of(new ParamKey(OWNER, "battles"), new RunValues.Entry("11", 0))));
        Path file = dir.resolve("values.lines");
        Files.writeString(file, values.format());
        ParamServe.load(file, LITERALS);
        assertTrue(ParamServe.bound(OWNER, "battles"));
        assertEquals(11, ParamServe.value(OWNER, "battles"));
    }

    private static byte[] bytes(String binaryName) throws IOException {
        try (InputStream in = ParamAdviceTest.class.getClassLoader()
                .getResourceAsStream(binaryName.replace('.', '/') + ".class")) {
            if (in == null) throw new IOException("no class " + binaryName);
            return in.readAllBytes();
        }
    }

    /** Defines one class from the given bytes, everything else from the test's own loader. */
    private static final class OneClass extends ClassLoader {
        private final String name;
        private final byte[] bytes;

        OneClass(String name, byte[] bytes) {
            super(ParamAdviceTest.class.getClassLoader());
            this.name = name;
            this.bytes = bytes;
        }

        @Override
        protected Class<?> loadClass(String wanted, boolean resolve) throws ClassNotFoundException {
            if (!wanted.equals(name)) return super.loadClass(wanted, resolve);
            synchronized (getClassLoadingLock(wanted)) {
                Class<?> found = findLoadedClass(wanted);
                return found != null ? found : defineClass(wanted, bytes, 0, bytes.length);
            }
        }
    }
}

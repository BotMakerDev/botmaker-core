// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run;

import com.botmaker.bot.params.ParamsWriter;
import org.junit.jupiter.api.Test;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunWriterJarTest {

    /** A bot with no plugin: the jar alone must write a value. */
    @Test
    void writesAValueByItself() throws Exception {
        Path jar = RunWriterJar.jar();
        try (URLClassLoader alone = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            Class<?> service = alone.loadClass(ParamsWriter.class.getName());
            Object writer = ServiceLoader.load(service, alone).findFirst().orElseThrow();
            Object java = service.getMethod("java", Object.class)
                    .invoke(writer, List.of("a", 1));

            assertTrue(java.toString().contains("List.of(\"a\",1)"), java.toString());
        }
    }

    @Test
    void goesLastAndOnlyWhereNoWriterIs() throws Exception {
        List<String> with = RunWriterJar.after(List.of("nowhere.jar"));

        assertEquals(List.of("nowhere.jar", RunWriterJar.jar().toString()), with);
        assertEquals(with, RunWriterJar.after(with));
        assertEquals(Optional.of("nowhere.jar"), with.stream().findFirst());
    }
}

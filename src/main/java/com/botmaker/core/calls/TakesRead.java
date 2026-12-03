// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.core.project.ProjectConfig;
import com.botmaker.java.edit.TakesWriter;
import com.botmaker.java.edit.TakesWriter.Setter;
import com.botmaker.java.parse.JavaLevel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * What a called bot takes, read from its {@code calls/Takes.java}: in its folder, or in its {@code .bmk}. A bot with
 * none (not yet opened since Takes existed) takes nothing a caller can set.
 */
final class TakesRead {

    private static final String SUFFIX = "/" + TakesWriter.PACKAGE + "/" + TakesWriter.CLASS + ".java";

    private TakesRead() {}

    static List<Setter> of(JavaLevel level, CalledBots.Source source) throws IOException {
        Optional<String> text = switch (source) {
            case CalledBots.Source.Folder folder -> inFolder(folder.dir());
            case CalledBots.Source.RunCopy copy -> inZip(copy.bmk());
            case CalledBots.Source.Bmk bmk -> inZip(bmk.bmk());
            case CalledBots.Source.Missing ignored -> Optional.empty();
        };
        return text.map(source1 -> TakesWriter.read(level, source1)).orElse(List.of());
    }

    private static Optional<String> inFolder(Path dir) throws IOException {
        Path file = ProjectConfig.forDirectory(dir).mainPackageDir().resolve(TakesWriter.PACKAGE)
                .resolve(TakesWriter.CLASS + ".java");
        return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
    }

    private static Optional<String> inZip(Path bmk) throws IOException {
        try (ZipFile zip = new ZipFile(bmk.toFile())) {
            Optional<? extends ZipEntry> entry = zip.stream()
                    .filter(e -> e.getName().startsWith("src/main/java/") && e.getName().endsWith(SUFFIX))
                    .min(Comparator.comparingInt(e -> e.getName().length()));
            if (entry.isEmpty()) return Optional.empty();
            try (InputStream in = zip.getInputStream(entry.get())) {
                return Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }
}

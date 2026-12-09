// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Bot folders and {@code .bmk}s for the calls tests: a pom of a coordinate, its links, and a main in a package. */
final class BotFolders {

    private BotFolders() {}

    static CalledBots.Places places(Path root) {
        return new CalledBots.Places(root.resolve("projects"), root.resolve("m2"), bot -> Optional.empty());
    }

    /** A project {@code projects/<name>} of {@code groupId:<name>}, its main in {@code com.<pkg>}, linking each link. */
    static Path folder(Path root, String groupId, String name, String pkg, String... links) throws IOException {
        Path dir = root.resolve("projects").resolve(name);
        Files.createDirectories(dir.resolve("src/main/java/com/" + pkg));
        Files.writeString(dir.resolve("pom.xml"), pom(groupId, name, links));
        Files.writeString(dir.resolve("src/main/java/com/" + pkg + "/Main.java"), main(pkg));
        return dir;
    }

    /** {@code m2/<g>/<a>/<v>/<a>-<v>.bmk} holding that pom and main. */
    static Path bmk(Path root, String groupId, String name, String version, String pkg, String... links)
            throws IOException {
        return bmk(root, groupId, name, version, pkg, Map.of(), links);
    }

    /** {@code m2/<g>/<a>/<v>/<a>-<v>.bmk} holding that pom and main, and each of {@code files} by its entry name. */
    static Path bmk(Path root, String groupId, String name, String version, String pkg, Map<String, String> files,
                    String... links) throws IOException {
        Path file = root.resolve("m2").resolve(groupId.replace('.', '/')).resolve(name).resolve(version)
                .resolve(name + "-" + version + ".bmk");
        Files.createDirectories(file.getParent());
        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("pom.xml"));
            zip.write(pom(groupId, name, links).getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("src/main/java/com/" + pkg + "/Main.java"));
            zip.write(main(pkg).getBytes(StandardCharsets.UTF_8));
            for (Map.Entry<String, String> each : new TreeMap<>(files).entrySet()) {
                zip.putNextEntry(new ZipEntry(each.getKey()));
                zip.write(each.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return file;
    }

    /** Each link is {@code groupId:artifactId:version}, a call property named as a link names it by default. */
    static String pom(String groupId, String artifactId, String... links) {
        StringBuilder properties = new StringBuilder();
        List<CalledBots.Link> named = new ArrayList<>();
        for (String link : links) {
            CalledBot bot = CalledBot.from(link);
            String name = LinkNames.next(bot, named);
            named.add(new CalledBots.Link(name, bot));
            properties.append("    <botmaker.call.%s>%s</botmaker.call.%s>\n".formatted(name, link, name));
        }
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>%s</groupId>
                  <artifactId>%s</artifactId>
                  <version>1.0.0-SNAPSHOT</version>
                  <properties>
                %s  </properties>
                </project>
                """.formatted(groupId, artifactId, properties);
    }

    /**
     * The bot's own marker {@code CalleeParam} beside {@code group} (a group file of {@code params/bot/}), its ids
     * {@code ids}: what gives each of the bot's parameters its id.
     */
    static void marker(Path group, String... ids) throws IOException {
        String pkg = "package " + group.getParent().toString().replace('\\', '/')
                .replaceFirst(".*/src/main/java/", "").replace('/', '.') + ";";
        Files.createDirectories(group.getParent());
        Files.writeString(group.resolveSibling("CalleeParam.java"), pkg + """

                import com.botmaker.bot.params.Param;
                import java.lang.annotation.ElementType;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                import java.lang.annotation.Target;

                @Param.Marker
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.METHOD)
                public @interface CalleeParam {
                    Id value();

                    enum Id { %s }
                }
                """.formatted(String.join(", ", ids)));
    }

    private static String main(String pkg) {
        return "package com." + pkg + ";\n\npublic class Main {\n    public static void main(String[] args) {}\n}\n";
    }
}

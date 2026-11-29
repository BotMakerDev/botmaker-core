// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.config;

import com.botmaker.bot.params.Params;
import com.botmaker.core.services.MavenService;

import org.apache.maven.model.io.xpp3.MavenXpp3Reader;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * {@code botmaker-bot-api} as a project depends on it: every pom names it from creation, and an older bot gets it on
 * open (spec {@code 2026-11-29-bot-contract-design.md} §5.1). A library, not a plugin.
 *
 * <p>The version is the bot-api this host carries, read from that jar's Maven descriptor, as {@link HostContract}'s is
 * baked from the contract pin: on a release the release's own. A {@code -SNAPSHOT} (a dev build) gives a project
 * {@link MavenService#BOT_API_FALLBACK_VERSION} outside dev mode and itself in dev mode.
 */
public final class HostBotApi {

    public static final String GROUP_ID = "com.github.BotMakerDev";
    public static final String ARTIFACT_ID = "botmaker-bot-api";

    private static final String DESCRIPTOR = "/META-INF/maven/" + GROUP_ID + "/" + ARTIFACT_ID + "/pom.properties";

    /** The carried bot-api's version as read, or {@code null} when its jar has no descriptor (a class directory). */
    private static final String CARRIED = read();

    private HostBotApi() {}

    /** The bot-api a project is given, never blank and never a SNAPSHOT. */
    public static String version() {
        return HostContract.orReleased(CARRIED, MavenService.BOT_API_FALLBACK_VERSION);
    }

    /** The bot-api a project in dev mode is given: a dev build's own {@code -SNAPSHOT}, else {@link #version()}. */
    public static String devVersion() {
        return HostContract.devVersion(CARRIED, MavenService.BOT_API_FALLBACK_VERSION);
    }

    private static String read() {
        try (InputStream in = Params.class.getResourceAsStream(DESCRIPTOR)) {
            if (in == null) return fromReactor();
            Properties properties = new Properties();
            properties.load(in);
            return properties.getProperty("version");
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * A reactor run ({@code mvn -pl botmaker-studio -am javafx:run}) loads bot-api from its {@code target/classes},
     * which has no descriptor: the version is that module's pom's, two folders up.
     */
    private static String fromReactor() {
        try {
            Path classes = Path.of(Params.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (!Files.isDirectory(classes) || classes.getParent() == null) return null;
            Path pom = classes.getParent().resolveSibling("pom.xml");
            if (!Files.isRegularFile(pom)) return null;
            try (Reader reader = Files.newBufferedReader(pom)) {
                return new MavenXpp3Reader().read(reader).getVersion();
            }
        } catch (Exception unreadable) {
            return null;
        }
    }
}

// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.edit.EditResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A change of the bots a bot calls is fitted at once (2026-12-02): its {@code calls/Bots.java} follows the pom when the
 * link changes, not at the next run's compile, so the blocks can name a bot as soon as it is linked.
 */
class BotLinksFitTest {

    private static final CoreServer.Idle SLOW = new CoreServer.Idle(Duration.ofMinutes(10), Duration.ofSeconds(30));

    @Test
    void anUnlinkRewritesTheNamesOfTheCalledBotsAtOnce(@TempDir Path cache, @TempDir Path projects) throws Exception {
        Path bot = projects.resolve("caller");
        Path main = bot.resolve("src/main/java/com/caller/Caller.java");
        Files.createDirectories(main.getParent());
        Files.writeString(main, "package com.caller;\npublic class Caller {\n    public static void main(String[] args) {"
                + "\n    }\n}\n");
        Files.writeString(bot.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><groupId>com.caller</groupId>\
                <artifactId>Caller</artifactId><version>1.0</version><dependencies>\
                <dependency><groupId>com.other</groupId><artifactId>SignOut</artifactId>\
                <version>0.1.0</version><type>bmk</type></dependency></dependencies></project>
                """);
        Path bots = bot.resolve("src/main/java/com/caller/calls/Bots.java");
        try (CoreMain.Running core = CoreMain.serve(cache, "1.0", SLOW, CoreServerTest.TEST_LIBRARIES, () -> { })) {
            CoreLauncher.Address at = new CoreLauncher.Address(core.server().port(), CoreLauncher.token(cache));
            try (CoreClient client = CoreClient.connect(at, "1.0", event -> { }, () -> { })) {
                assertInstanceOf(EditResult.Accepted.class, client.open(bot.toAbsolutePath().normalize()));
                assertTrue(Files.readString(bots).contains("SIGN_OUT"), "the open fits: " + Files.readString(bots));

                assertInstanceOf(EditResult.Accepted.class, client.unlinkBot("com.other:SignOut"));
                assertFalse(Files.readString(bots).contains("SIGN_OUT"),
                        "the unlink fits, before any run: " + Files.readString(bots));
            }
        }
    }
}

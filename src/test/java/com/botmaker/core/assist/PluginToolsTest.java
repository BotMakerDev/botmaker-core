// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.core.plugin.HomeServices;
import com.botmaker.plugin.api.assist.AgentReply;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A plugin's tool served by the core with no Studio: no screen, and a tool that reaches for one says so. */
class PluginToolsTest {

    @Test
    void aToolThatReachesForJavaFxNeedsStudio() {
        assertTrue(PluginTools.needsScreen(new IllegalStateException("Toolkit not initialized")));
        assertTrue(PluginTools.needsScreen(new RuntimeException("wrapped",
                new NoClassDefFoundError("javafx/scene/Node"))));
        assertFalse(PluginTools.needsScreen(new IllegalArgumentException("No such setting: speed")));
        assertFalse(PluginTools.needsScreen(new IllegalStateException("C:/javafx-games/x.png is missing")),
                "a message that only mentions javafx");
        assertTrue(PluginTools.needsStudio("botmaker_setup").startsWith("botmaker_setup needs BotMaker Studio open"));
        assertEquals(Boolean.TRUE, PluginTools.needsScreenAnswer("botmaker_setup").meta().get(PluginTools.NEEDS_SCREEN),
                "marked, so a Studio on the same bot answers it instead");
    }

    @Test
    void aToolThatReachesForABotWithNoneOpenSaysSo() {
        RuntimeException wrapped = new RuntimeException("the tool failed", new HomeServices.NeedsBot());
        assertTrue(PluginTools.needsBot(wrapped).orElseThrow().contains("open_project"));
        assertTrue(PluginTools.needsBot(new IllegalStateException("other")).isEmpty());
    }

    @Test
    void theCoresContextHasNoScreen() {
        var context = PluginTools.screenless(null, () -> { });
        assertTrue(context.frame().isEmpty());
        assertTrue(context.watchedArea().isEmpty());
    }

    /** A plugin's tool refuses a missing screen in its own words: marked, so a Studio on the same bot answers it. */
    @Test
    void aRefusalAfterAskingForTheScreenNeedsStudio() {
        McpSchema.CallToolResult looked = PluginTools.answered(context -> {
            context.frame();
            return AgentReply.refused("The screen the bot watches cannot be captured.");
        }, null);
        assertEquals(Boolean.TRUE, looked.meta().get(PluginTools.NEEDS_SCREEN));
        assertTrue(looked.isError());
        assertTrue(looked.content().toString().contains("cannot be captured"), "its words kept");

        McpSchema.CallToolResult where = PluginTools.answered(context -> {
            context.watchedArea();
            return AgentReply.refused("Studio watches no window or area on this desktop.");
        }, null);
        assertEquals(Boolean.TRUE, where.meta().get(PluginTools.NEEDS_SCREEN));
    }

    @Test
    void anAnswerThatNeededNoScreenStays() {
        McpSchema.CallToolResult refused = PluginTools.answered(
                context -> AgentReply.refused("No such setting: speed"), null);
        assertFalse(marked(refused), "refused without asking for the screen");

        McpSchema.CallToolResult done = PluginTools.answered(context -> {
            context.frame();
            return AgentReply.text("Read from the emulator.");
        }, null);
        assertFalse(marked(done), "it answered without the screen");
    }

    private static boolean marked(McpSchema.CallToolResult result) {
        return result.meta() != null && result.meta().containsKey(PluginTools.NEEDS_SCREEN);
    }
}

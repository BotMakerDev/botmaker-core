// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinkNamesTest {

    private static final CalledBot DEV = CalledBot.from("com.github.x:botmaker-google-sign-in:0.1.0-SNAPSHOT");
    private static final CalledBot RELEASE = CalledBot.from("com.github.x:botmaker-google-sign-in:0.2.0");

    @Test
    void firstCopyIsArtifactId() {
        assertEquals("BOTMAKER_GOOGLE_SIGN_IN", LinkNames.next(RELEASE, List.of()));
    }

    @Test
    void furtherReleaseAppendsVersion() {
        assertEquals("BOTMAKER_GOOGLE_SIGN_IN_0_2_0",
                LinkNames.next(RELEASE, List.of(new CalledBots.Link("BOTMAKER_GOOGLE_SIGN_IN", DEV))));
    }

    @Test
    void furtherSnapshotIsDev() {
        assertEquals("BOTMAKER_GOOGLE_SIGN_IN_DEV",
                LinkNames.next(DEV, List.of(new CalledBots.Link("BOTMAKER_GOOGLE_SIGN_IN", RELEASE))));
    }

    @Test
    void aTakenDefaultCounts() {
        CalledBot other = CalledBot.from("com.github.y:botmaker-google-sign-in:1.0");
        assertEquals("BOTMAKER_GOOGLE_SIGN_IN_1_0",
                LinkNames.next(other, List.of(new CalledBots.Link("BOTMAKER_GOOGLE_SIGN_IN", RELEASE))));
        assertEquals("BOTMAKER_GOOGLE_SIGN_IN_0_2_0_2", LinkNames.next(RELEASE, List.of(
                new CalledBots.Link("BOTMAKER_GOOGLE_SIGN_IN", DEV),
                new CalledBots.Link("BOTMAKER_GOOGLE_SIGN_IN_0_2_0", DEV))));
    }

    @Test
    void namesAreUpperSnake() {
        assertTrue(LinkNames.valid("SIGN_IN_2"));
        assertFalse(LinkNames.valid("signIn"));
        assertFalse(LinkNames.valid("2_SIGN"));
        assertFalse(LinkNames.valid(""));
    }
}

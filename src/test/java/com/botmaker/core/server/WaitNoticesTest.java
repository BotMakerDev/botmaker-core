// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.server;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.claims.RunRegistry.LiveRun;
import com.botmaker.core.run.claims.StoredStatus;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WaitNoticesTest {

    private static final String SDK = "com.github.BotMakerDev:botmaker-sdk";
    private static final Path FOLDER = Path.of("/live-runs");

    private final List<String> desk = new ArrayList<>();
    private final AtomicReference<List<LiveRun>> live = new AtomicReference<>(List.of());
    private final WaitNotices notices = new WaitNotices(new WaitNotices.Desk() {
        @Override
        public void show(String key, String words, Path icon) {
            desk.add("show " + key + " " + words + (icon == null ? "" : " @" + icon));
        }

        @Override
        public void close(String key) {
            desk.add("close " + key);
        }
    }, live::get, FOLDER);

    private static StoredStatus status(String headline, boolean waits, StoredStatus.Shot... pictures) {
        return new StoredStatus(headline, 0, 0, List.of(), List.of(pictures), waits, 0);
    }

    private static LiveRun run(String id, StoredStatus status) {
        LiveRun self = LiveRun.ofThisProcess(id, "farm", List.of());
        return new LiveRun(id, "farm", self.pid(), self.startedMillis(), List.of(), List.of(),
                status == null ? Map.of() : Map.of(SDK, status));
    }

    /** Two runs that wait keep a notice each, the picture the icon, and each closes when its run waits no more. */
    @Test
    void twoRunsKeepTheirOwnNotices() {
        live.set(List.of(run("r1", status("Type the code", true, new StoredStatus.Shot("r1~0a.png", ""))),
                run("r2", status("Approve on the phone", true))));
        notices.refresh();
        notices.refresh();
        assertEquals(List.of("show r1 Type the code @/live-runs/r1~0a.png", "show r2 Approve on the phone"), desk,
                "unchanged words show once");

        desk.clear();
        live.set(List.of(run("r1", status("Collecting", false)), run("r2", status("Approve on the phone", true))));
        notices.refresh();
        assertEquals(List.of("close r1"), desk);

        desk.clear();
        live.set(List.of());
        notices.refresh();
        assertEquals(List.of("close r2"), desk, "a run gone from the registry closes its notice");
    }

    /** This core's own run, held nowhere, shows what it told until it says none or ends; close takes all back. */
    @Test
    void theCoresOwnRunShowsUntilItEnds() {
        notices.told(new CoreEvent.RunStatus("", SDK, status("Pick the tiles", true)));
        notices.ended("");
        notices.told(new CoreEvent.RunStatus("r3", SDK, status("Type the code", true)));
        notices.told(new CoreEvent.RunStatus("r3", SDK, CoreEvent.RunStatus.NONE));
        notices.told(new CoreEvent.RunStatus("r4", SDK, status("Approve", true)));
        notices.close();

        assertEquals(List.of("show " + WaitNotices.THIS_RUN + " Pick the tiles", "close " + WaitNotices.THIS_RUN,
                "show r3 Type the code", "close r3", "show r4 Approve", "close r4"), desk);
    }
}

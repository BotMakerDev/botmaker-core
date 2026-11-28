// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.botmaker.core.run;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.shared.ipc.TelemetryEvent;
import com.botmaker.shared.ipc.TelemetryFrame;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RunTelemetryTest {

    /** What the run waits on its user for is told to every client as a RunWaiting, and never relayed as bytes. */
    @Test
    void aWaitIsToldAndNotRelayed() throws IOException {
        List<CoreEvent> told = new ArrayList<>();
        List<byte[]> relayed = new ArrayList<>();
        RunTelemetry.Listener listener = new RunTelemetry.Listener() {
            @Override
            public void trace(TraceLine line) {
            }

            @Override
            public void frame(byte[] payload) {
                relayed.add(payload);
            }
        };

        RunTelemetry.publish(told::add, listener, frameOf(new TelemetryEvent.Waiting("Approve the sign-in: 64")));
        RunTelemetry.publish(told::add, listener, frameOf(new TelemetryEvent.Waiting("")));
        RunTelemetry.publish(told::add, listener, frameOf(new TelemetryEvent.Step("Collect", "", 3)));

        assertEquals(List.of(new CoreEvent.RunWaiting("Approve the sign-in: 64"), new CoreEvent.RunWaiting("")), told);
        assertEquals(1, relayed.size(), "only the step is relayed");
    }

    private static byte[] frameOf(TelemetryEvent event) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TelemetryFrame.write(new DataOutputStream(bytes), event);
        return bytes.toByteArray();
    }
}

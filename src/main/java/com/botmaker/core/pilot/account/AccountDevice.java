// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.account;

/**
 * One device of the BotMaker account, as the relay lists it: its id, the name the phone gave itself, and when the relay
 * last saw it (ISO-8601, as the relay wrote it).
 */
public record AccountDevice(String deviceId, String name, String lastSeen) {
    public AccountDevice {
        if (deviceId == null || deviceId.isBlank()) throw new IllegalArgumentException("a device has an id");
        name = name == null ? "" : name;
        lastSeen = lastSeen == null ? "" : lastSeen;
    }
}

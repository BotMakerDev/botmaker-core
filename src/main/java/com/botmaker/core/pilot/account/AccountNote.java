// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.account;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.List;

/**
 * What the core tells the one client that asked about the BotMaker account ({@code Reply.Account}): never an event, a
 * dashboard row or a call log line, as a check code is for the user's eyes only.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "note")
@JsonSubTypes({
        @JsonSubTypes.Type(value = AccountNote.JoinAsked.class, name = "joinAsked"),
        @JsonSubTypes.Type(value = AccountNote.CheckCode.class, name = "checkCode"),
        @JsonSubTypes.Type(value = AccountNote.OpenFailed.class, name = "openFailed"),
        @JsonSubTypes.Type(value = AccountNote.Devices.class, name = "devices"),
        @JsonSubTypes.Type(value = AccountNote.BotOffered.class, name = "botOffered")})
public sealed interface AccountNote {

    /** A phone of the account asks to join this PC (heard by a client that sent {@code AccountWatch}). */
    record JoinAsked(String requestId, String deviceName) implements AccountNote {
    }

    /** The check code of the join request this client opened: the phone's reveal matched its commit. */
    record CheckCode(String requestId, String code) implements AccountNote {
        @Override
        public String toString() {
            return "CheckCode[requestId=" + requestId + ", code=…]";
        }
    }

    /** The join request this client opened could not be checked: why, a sentence to show. No code. */
    record OpenFailed(String requestId, String reason) implements AccountNote {
    }

    /** The account's devices, told just before the answer to the devices or remove-device ask of id {@code asked}. */
    record Devices(long asked, List<AccountDevice> devices) implements AccountNote {
        public Devices {
            devices = devices == null ? List.of() : List.copyOf(devices);
        }
    }

    /** A bot sent to this PC from the website waits (heard by a client that sent {@code OfferWatch}). */
    record BotOffered(BotOffer offer) implements AccountNote {
    }
}

// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.account;

import com.botmaker.core.sharing.PublisherRank;

/**
 * A catalog bot the account sent to this PC from the website (*Send to my PC*), waiting for the user to open it or let
 * it go. Only a bot the signed catalog lists is offered; what Studio shows comes from the catalog's row, never from the
 * relay.
 *
 * @param repo  its {@code owner/name} as the catalog lists it now
 * @param name  its name in the catalog
 * @param owner its publisher
 * @param rank  its publisher's rank
 */
public record BotOffer(String repo, String name, String owner, PublisherRank rank) {
}

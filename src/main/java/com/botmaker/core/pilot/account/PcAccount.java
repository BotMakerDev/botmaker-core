// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.account;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;

/**
 * This PC's side of a BotMaker account, over the relay's control socket: it claims the PC for the signed-in account,
 * answers phones that ask to join it, and re-keys when a device is removed (that part needs no caller).
 *
 * <p>Joining is commit then reveal: the phone committed to its key and a secret salt before the PC picks its nonce, so
 * a relay that swaps the key cannot grind one that shows the same 6 digits. {@link #open} sends the PC's nonce and
 * completes with the check code only once the phone's revealed salt matches its commit; only then may
 * {@link #approve} seal the pairing to that key. Nothing secret (keys, salts, nonces, commits, ID tokens, sealed
 * blobs) is logged.
 */
public interface PcAccount {

    /** How the relay answered a claim. */
    enum ClaimResult {
        /** The signed-in account owns this PC now (or already did). */
        CLAIMED,
        /** Another account owns this PC: it must release it first. */
        OWNED,
        /** The relay did not accept the ID token. */
        BAD_TOKEN,
        /** The relay has accounts turned off. */
        ACCOUNTS_OFF
    }

    /** A phone of the account asks to join this PC; {@code deviceName} is the name the phone gave itself. */
    record JoinRequest(String requestId, String deviceName) {}

    /**
     * Claims this PC for the account of {@code idToken} (a Firebase ID token), under the display name {@code pcName}.
     * Fails when the relay is not connected or does not answer.
     */
    CompletableFuture<ClaimResult> claim(String idToken, String pcName);

    /** Takes this PC out of its account; the relay then asks it to re-key, which it does by itself. */
    void release();

    /** The join requests the relay passes on, as they come. */
    Flow.Publisher<JoinRequest> joinRequests();

    /**
     * The bots the account sent to this PC from the website, each its {@code owner/name} as the relay passed it on
     * ({@code open-bot}): unchecked, so nothing is offered until the signed catalog lists it.
     */
    Flow.Publisher<String> botsSent();

    /**
     * Opens join request {@code requestId}: sends {@code join-open} with a fresh random 32-byte nonce, and completes
     * with the 6-digit check code once the phone's reveal matches its commit. Fails when the request is unknown, when
     * another approver opened it first, when it is refused or expires, or when the reveal does not match the commit
     * (the request is then refused).
     */
    CompletableFuture<String> open(String requestId);

    /**
     * Approves join request {@code requestId}: seals this PC's pairing to the phone's key and sends it.
     *
     * @throws IllegalStateException when the request is unknown or its reveal was not verified: nothing is sent
     */
    void approve(String requestId);

    /** Refuses join request {@code requestId}, opening it first if this PC has not (only the opener may answer). */
    void refuse(String requestId);
}

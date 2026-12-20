// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

/**
 * A relay frame failed to open (wrong tag, too short, bad kind, out of order) or the {@link RelayCrypto} that threw
 * it is dead. The connection must end: the one caller that sees this closes the socket. The message never holds key
 * or plaintext bytes.
 */
public final class RelayCryptoException extends RuntimeException {

    RelayCryptoException(String message) {
        super(message);
    }

    RelayCryptoException(String message, Throwable cause) {
        super(message, cause);
    }
}

// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport;

import com.botmaker.core.pilot.PairingStore;
import com.botmaker.core.pilot.transport.relay.RelayClient;

import java.net.URI;
import java.util.concurrent.CompletionStage;
import java.util.function.LongSupplier;

/**
 * {@link TransportKind#RELAY}: BotMaker's relay at {@code pilot.botmakerhub.com}, a blind pipe that the PC and the
 * phone both dial out to. The Pilot server binds loopback; {@link RelayClient} keeps this PC's control socket to the
 * relay and, for each phone the relay announces, bridges an encrypted data socket to the local {@code /ws}.
 *
 * <h2>The protocol, as the phone (Task 13) must speak it</h2>
 * <ol>
 *   <li>The phone scans {@code <base>/p/<pcId>#t=<token>&k=<key>}: the token and the 32-byte relay key (base64url, no
 *       padding) ride in the fragment only, so no server ever sees them.</li>
 *   <li>It opens {@code wss://<host>/relay/phone/<pcId>} and sends, as its first text frame,
 *       {@code {"type":"hello","v":1,"salt":"<16 random bytes, base64url, no padding>"}}. Before the PC is there the
 *       relay may answer {@code offline} or {@code busy} (text) and close.</li>
 *   <li>The PC's data socket sends its own hello; the relay forwards it as a text frame. Each side derives its keys
 *       once it holds both salts: the PC {@code pcSide(key, phoneSalt, pcSalt)}, the phone
 *       {@code phoneSide(key, phoneSalt, pcSalt)} (see {@code RelayCrypto}).</li>
 *   <li>After the hellos, the phone's <b>first ciphertext frame</b> (a binary frame) is kind 0 (text) with the UTF-8
 *       JSON payload {@code {"token":"<token>"}} (ruling R14). The PC opens it and connects
 *       {@code ws://127.0.0.1:<port>/ws?token=<urlencoded token>} on itself.</li>
 *   <li>From then on every phone frame is one local WebSocket message, kind 0 as text and kind 1 as binary, and every
 *       message of the local server goes back sealed with its own kind: the Pilot wire (input, runs, frames…) unchanged
 *       inside. The relay passes binary frames unread; text frames are only its own messages.</li>
 *   <li>Once the local server took the token (its first message arrives), the PC sends {@code paired{connId}} and the
 *       relay tells the phone {@code {"type":"paired","v":1}}; only then may the phone send {@code register-push}.</li>
 *   <li>A frame that does not open (a wrong key), a first frame that is no token, or a token the server refuses
 *       ({@link com.botmaker.core.pilot.PilotServer#BAD_TOKEN} with {@code BAD_TOKEN_REASON}), and a token reset on
 *       this PC: the PC sends {@code refused{connId}} and the relay closes the phone with 1008 {@code "The PC
 *       refused"}. The relay does not pass the PC's reason on, so the phone shows the copy itself on that close:
 *       {@code The pairing changed: scan the code again.}</li>
 *   <li><b>Kind 2, close (ruling R15).</b> When the local server closes the phone's socket for any other reason (a
 *       disconnect on the PC: 1008 {@code "disconnected on the computer"}; a stop: 1001), the PC seals one frame of
 *       kind 2 whose UTF-8 JSON payload is {@code {"code":<int>,"reason":"<text>"}}, the local close's code and
 *       reason, and then ends the pipe. The phone acts on that code and reason as if the server had closed it
 *       directly. Not sent on a refusal (above), nor when the PC itself ended the bridge. A kind-2 frame from the
 *       phone ends the bridge. Any end without one reaches the phone as the relay's 1000.</li>
 * </ol>
 *
 * <p>Both directions are bounded: the bridge reads the next frame of one side only after the other side took the
 * last one, so at most one frame per direction waits in it, and the relay paces the PC by not reading.
 */
public final class RelayTransport implements PilotTransport {

    /** The system property that points the transport at another relay (tests, a VPS). */
    public static final String BASE_PROPERTY = "botmaker.pilot.relay";
    public static final String DEFAULT_BASE = "https://pilot.botmakerhub.com";

    private final String base;
    private final PairingStore store;
    private final RelayClient client;

    public RelayTransport(URI relayBase, PairingStore store) {
        this(relayBase, store, RelayClient.Timing.DEFAULT);
    }

    public RelayTransport(URI relayBase, PairingStore store, RelayClient.Timing timing) {
        this(relayBase, store, timing, System::nanoTime);
    }

    /** @param nanos the clock of the wake cap, like {@link System#nanoTime}; a test steps its own */
    public RelayTransport(URI relayBase, PairingStore store, RelayClient.Timing timing, LongSupplier nanos) {
        this.base = RelayClient.trimmed(relayBase);
        this.store = store;
        this.client = new RelayClient(relayBase, store, timing, nanos);
    }

    /** {@value #BASE_PROPERTY} when set, else {@value #DEFAULT_BASE}. */
    public static URI defaultBase() {
        String set = System.getProperty(BASE_PROPERTY);
        return URI.create(set == null || set.isBlank() ? DEFAULT_BASE : set.strip());
    }

    /** The socket address of {@code path} on the relay at {@code base}: {@code ws} for {@code http}, {@code wss} for {@code https}. */
    public static URI socketUri(URI base, String path) {
        return RelayClient.socketUri(base, path);
    }

    @Override
    public TransportKind kind() {
        return TransportKind.RELAY;
    }

    @Override
    public Availability available() {
        return client.healthy() ? Availability.yes()
                : Availability.no(RelayClient.UNREACHABLE, RelayClient.UNREACHABLE_FIX);
    }

    @Override
    public String bindHost() {
        return "127.0.0.1";
    }

    @Override
    public Opened open(int port) {
        try {
            return Opened.at(page(client.open(port)));
        } catch (RelayClient.Failure failure) {
            return Opened.failed(failure.getMessage());
        }
    }

    /**
     * {@code <base>/p/<pcId>#t=<token>&k=<key>}, the key minted on first use. The page is built from the identity held
     * now, not {@code baseUrl}: a PC the relay forgot registers again while open, and its link changes with it.
     */
    @Override
    public String pairingLink(String baseUrl, String token) {
        String id = store.relayId();
        return (id == null ? baseUrl : page(id)) + "#t=" + token + "&k=" + client.key();
    }

    @Override
    public CompletionStage<Void> lost() {
        return client.lost();
    }

    /** Sends {@code {"type":"wake","v":1}} on the control socket, at most once a minute, and not at all while it is down. */
    @Override
    public boolean wake() {
        return client.wake();
    }

    @Override
    public void tokenReset() {
        client.tokenReset();
    }

    /** This PC's BotMaker-account side over the relay: claim, join requests, re-key. */
    public com.botmaker.core.pilot.account.PcAccount account() {
        return client.account();
    }

    /** The token reset a relay's {@code rekey-due} runs before it seals the new pairing to the account's devices. */
    public void rekeyWith(Runnable reset) {
        client.rekeyWith(reset);
    }

    @Override
    public void close() {
        client.close();
    }

    private String page(String pcId) {
        return base + "/p/" + pcId;
    }

    @Override
    public String toString() {
        return "RelayTransport[" + base + ", " + client + "]";
    }
}

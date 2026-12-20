// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.PairingStore;
import com.botmaker.core.pilot.account.PcAccount;
import com.botmaker.shared.Diag;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * {@link PcAccount} over this PC's relay control socket ({@link RelayClient}). The relay's account messages to the PC
 * come in through {@link #handle}; what the PC answers goes out on the control socket.
 *
 * <p>Join requests, commit then reveal (the accounts spec, "Joining a PC"): a {@code join-request} carries the phone's
 * public key and its commit; {@link #open} sends {@code join-open} with a fresh nonce; the relay forwards the phone's
 * {@code join-reveal} salt to this PC alone; the PC checks {@code Seal.commit(publicKey, salt)} against the commit in
 * constant time, and only then completes the check code and lets {@link #approve} seal the pairing. A mismatch refuses
 * the request. The PC always opens before it answers, a refusal included: the relay takes answers from the opener only.
 *
 * <p>Re-key ({@code rekey-due}): the pairing token and relay key are reset through the reset path the Pilot gives
 * ({@link #rekeyWith}), then the new pairing is sealed to every listed device and sent as {@code rekeyed}. A
 * {@code rekey-due} that arrives before that path is set (the control socket opens before the Pilot holds the server)
 * waits for it: sealing the old pairing would let the removed device in.
 *
 * <p>Nothing secret is logged: no key, salt, nonce, commit, ID token, token or sealed blob; request ids and counts only.
 */
final class RelayAccount implements PcAccount, AutoCloseable {

    /** A join request is dropped this long after it came: the relay's 10 minutes, and a little more. */
    static final Duration REQUEST_LIFE = Duration.ofMinutes(10).plusSeconds(30);
    /** Join requests held at most; the relay caps a PC at 3 pending. */
    static final int MAX_PENDING = 16;
    /** How long a claim waits for the relay's answer. */
    static final Duration CLAIM_WAIT = Duration.ofSeconds(30);
    /** The relay's cap on a device or PC name, in characters. */
    static final int MAX_NAME = 64;
    private static final int MAX_ID_TOKEN = 16 * 1024;
    private static final Pattern CODE = Pattern.compile("[a-z-]{1,32}");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    /** One join request the relay passed on. Fields after the finals are guarded by the account's lock. */
    private static final class Request {
        final String id;
        final byte[] publicKey;
        final byte[] commit;
        final CompletableFuture<String> code = new CompletableFuture<>();
        /** This PC's nonce, once it opened the request. */
        byte[] nonce;
        /** When it was opened, in open order: an error of {@code join-open} names no request. */
        long openedAs;
        /** The phone's reveal matched its commit: approving it may seal. */
        boolean verified;

        Request(String id, byte[] publicKey, byte[] commit) {
            this.id = id;
            this.publicKey = publicKey;
            this.commit = commit;
        }
    }

    /** A device a re-key seals to. */
    private record Device(String id, byte[] publicKey) {}

    private final RelayClient client;
    private final PairingStore store;
    private final SubmissionPublisher<JoinRequest> requests = new SubmissionPublisher<>();

    private final Object lock = new Object();
    // Guarded by lock.
    private final Map<String, Request> pending = new LinkedHashMap<>();
    private final Deque<CompletableFuture<ClaimResult>> claims = new ArrayDeque<>();
    private long opens;
    private Runnable reset;
    private List<Device> rekeyOwed;
    private boolean closed;

    /** The relay said this PC is claimed; a release clears it. */
    private volatile boolean claimed;

    RelayAccount(RelayClient client, PairingStore store) {
        this.client = client;
        this.store = store;
    }

    // ---- PcAccount ----

    @Override
    public CompletableFuture<ClaimResult> claim(String idToken, String pcName) {
        if (idToken == null || idToken.isBlank() || idToken.length() > MAX_ID_TOKEN) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("No ID token to claim this PC with."));
        }
        CompletableFuture<ClaimResult> answer = new CompletableFuture<>();
        boolean sent;
        synchronized (lock) {
            // Sent under the lock, so the answers come back in the order of the queue.
            claims.addLast(answer);
            sent = client.sendControl(RelayMessages.claim(idToken, displayName(pcName)));
            if (!sent) claims.remove(answer);
        }
        if (!sent) {
            answer.completeExceptionally(new IllegalStateException(RelayClient.UNREACHABLE));
            return answer;
        }
        answer.orTimeout(CLAIM_WAIT.toMillis(), TimeUnit.MILLISECONDS).whenComplete((result, failure) -> {
            if (failure != null) {
                synchronized (lock) {
                    claims.remove(answer);
                }
            }
        });
        return answer;
    }

    @Override
    public void release() {
        claimed = false;
        if (!client.sendControl(RelayMessages.release())) {
            Diag.info(RelayClient.TAG, "relay: release not sent (control socket down)");
        }
    }

    @Override
    public Flow.Publisher<JoinRequest> joinRequests() {
        return requests;
    }

    @Override
    public CompletableFuture<String> open(String requestId) {
        Request request;
        byte[] nonce = random32();
        synchronized (lock) {
            request = pending.get(requestId);
            if (request == null) {
                return CompletableFuture.failedFuture(new IllegalStateException("This join request is no longer open."));
            }
            if (request.nonce != null) return request.code;
            request.nonce = nonce;
            request.openedAs = ++opens;
        }
        if (!client.sendControl(RelayMessages.joinOpen(requestId, nonce))) {
            synchronized (lock) {
                if (request.nonce == nonce) request.nonce = null;
            }
            return CompletableFuture.failedFuture(new IllegalStateException(RelayClient.UNREACHABLE));
        }
        return request.code;
    }

    @Override
    public void approve(String requestId) {
        Request request;
        synchronized (lock) {
            request = pending.get(requestId);
            if (request == null || !request.verified) {
                throw new IllegalStateException("This join request was not checked: nothing was sent.");
            }
            pending.remove(requestId);
        }
        byte[] pairing = pairing();
        if (pairing == null) throw new IllegalStateException("This PC has no pairing to share yet.");
        byte[] sealed = Seal.seal(request.publicKey, pairing);
        if (!client.sendControl(RelayMessages.approve(requestId, sealed))) {
            throw new IllegalStateException(RelayClient.UNREACHABLE);
        }
        Diag.info(RelayClient.TAG, "relay: join request " + requestId + " approved");
    }

    @Override
    public void refuse(String requestId) {
        Request request;
        byte[] nonce = null;
        synchronized (lock) {
            request = pending.remove(requestId);
            if (request == null) return;
            if (request.nonce == null) {
                nonce = random32();
                request.nonce = nonce;
            }
        }
        // Only the opener may answer: a request this PC never opened is opened first, in the same order on the socket.
        if (nonce != null) client.sendControl(RelayMessages.joinOpen(requestId, nonce));
        client.sendControl(RelayMessages.refuse(requestId));
        request.code.completeExceptionally(new IllegalStateException("The join request was refused."));
        Diag.info(RelayClient.TAG, "relay: join request " + requestId + " refused");
    }

    // ---- wiring ----

    /**
     * The reset of the pairing token and relay key (the Pilot's token reset). A {@code rekey-due} that came before is
     * done now.
     */
    void rekeyWith(Runnable resetPath) {
        boolean owed;
        synchronized (lock) {
            reset = resetPath;
            owed = rekeyOwed != null;
        }
        if (owed) client.later(this::rekeyNow, Duration.ZERO);
    }

    /** Whether the relay said this PC is claimed (since the last release). */
    boolean claimed() {
        return claimed;
    }

    /** A QR-paired phone proved itself over the pipe: told to the relay when this PC is claimed; false otherwise. */
    boolean deviceApproved(String deviceId, String idToken) {
        if (!claimed || !RelayMessages.isId(deviceId) || idToken == null || idToken.isEmpty()
                || idToken.length() > MAX_ID_TOKEN) {
            return false;
        }
        return client.sendControl(RelayMessages.deviceApproved(deviceId, idToken));
    }

    /** A relay message of {@code type} on the control socket. */
    void handle(String type, String text) {
        JsonNode node = RelayMessages.node(text);
        if (node == null) return;
        switch (type) {
            case "claimed" -> claimAnswered(ClaimResult.CLAIMED, null);
            case "claim-refused" -> claimRefused(RelayMessages.field(text, "reason"));
            case "join-request" -> joinRequest(node);
            case "join-reveal" -> reveal(node);
            case "rekey-due" -> rekeyDue(node);
            case "error" -> error(RelayMessages.field(text, "of"), RelayMessages.field(text, "reason"),
                    RelayMessages.field(text, "requestId"));
            default -> {
            }
        }
    }

    @Override
    public void close() {
        List<Request> left;
        List<CompletableFuture<ClaimResult>> waiting;
        synchronized (lock) {
            closed = true;
            left = new ArrayList<>(pending.values());
            pending.clear();
            waiting = new ArrayList<>(claims);
            claims.clear();
        }
        IllegalStateException gone = new IllegalStateException("The relay link closed.");
        left.forEach(r -> r.code.completeExceptionally(gone));
        waiting.forEach(f -> f.completeExceptionally(gone));
        requests.close();
    }

    // ---- the relay's messages ----

    private void claimRefused(String reason) {
        ClaimResult result = switch (reason == null ? "" : reason) {
            case "owned" -> ClaimResult.OWNED;
            case "bad-token" -> ClaimResult.BAD_TOKEN;
            case "accounts-off" -> ClaimResult.ACCOUNTS_OFF;
            default -> null;
        };
        claimAnswered(result, result == null ? "The relay refused the claim (" + code(reason) + ")." : null);
    }

    private void claimAnswered(ClaimResult result, String failure) {
        CompletableFuture<ClaimResult> answer;
        synchronized (lock) {
            answer = claims.pollFirst();
        }
        claimed = result == ClaimResult.CLAIMED;
        Diag.info(RelayClient.TAG, "relay: claim answered " + (result == null ? code(null) : result));
        if (answer == null) return;
        if (result != null) {
            answer.complete(result);
        } else {
            answer.completeExceptionally(new IllegalStateException(failure));
        }
    }

    private void joinRequest(JsonNode node) {
        String requestId = text(node, "requestId");
        String pcId = text(node, "pcId");
        String deviceName = text(node, "deviceName");
        byte[] publicKey = RelayMessages.bytes(node, "publicKey", Seal.KEY_BYTES);
        byte[] commit = RelayMessages.bytes(node, "commit", Seal.KEY_BYTES);
        if (!RelayMessages.isId(requestId) || publicKey == null || commit == null || !isName(deviceName)
                || (pcId != null && store.relayId() != null && !pcId.equals(store.relayId()))) {
            Diag.info(RelayClient.TAG, "relay: a join request was malformed and ignored");
            return;
        }
        Request request = new Request(requestId, publicKey, commit);
        synchronized (lock) {
            if (closed || pending.containsKey(requestId)) return;
            if (pending.size() >= MAX_PENDING) {
                Diag.info(RelayClient.TAG, "relay: join request " + requestId + " ignored (" + pending.size() + " held)");
                return;
            }
            pending.put(requestId, request);
        }
        client.later(() -> expire(request), REQUEST_LIFE);
        Diag.info(RelayClient.TAG, "relay: join request " + requestId);
        requests.offer(new JoinRequest(requestId, deviceName), (subscriber, dropped) -> false);
    }

    private void expire(Request request) {
        synchronized (lock) {
            if (pending.get(request.id) != request) return;
            pending.remove(request.id);
        }
        request.code.completeExceptionally(new IllegalStateException("The join request expired."));
    }

    /**
     * The joiner's salt for a request this PC opened: its commit is checked in constant time before any code is shown.
     * A salt that does not match (the relay swapped the key, or the phone is broken) refuses the request.
     */
    private void reveal(JsonNode node) {
        String requestId = text(node, "requestId");
        byte[] salt = RelayMessages.bytes(node, "salt", Seal.KEY_BYTES);
        Request request;
        byte[] nonce;
        synchronized (lock) {
            request = requestId == null ? null : pending.get(requestId);
            if (request == null || request.nonce == null || request.verified || request.code.isDone()) return;
            nonce = request.nonce;
        }
        boolean matches = salt != null
                && MessageDigest.isEqual(Seal.commit(request.publicKey, salt), request.commit);
        if (!matches) {
            synchronized (lock) {
                if (pending.get(requestId) == request) pending.remove(requestId);
            }
            client.sendControl(RelayMessages.refuse(requestId));
            request.code.completeExceptionally(new SecurityException(
                    "The phone's key does not match what it sent first, so the request was refused."));
            Diag.warn(RelayClient.TAG, "relay: join request " + requestId + " failed its commit check; refused");
            return;
        }
        String code = Seal.checkCode(request.publicKey, salt, nonce);
        synchronized (lock) {
            if (pending.get(requestId) != request) return;
            request.verified = true;
        }
        request.code.complete(code);
    }

    /** An {@code error} the relay answered a PC message with. */
    private void error(String of, String reason, String requestId) {
        Diag.info(RelayClient.TAG, "relay: " + code(of) + " refused (" + code(reason) + ")");
        if (!"join-open".equals(of)) return;
        Request failed;
        synchronized (lock) {
            failed = RelayMessages.isId(requestId) ? pending.get(requestId) : null;
            if (failed == null) {
                // The relay's error names no request: it answers the PC's messages in order and a successful open has
                // no answer, so the failed one is taken to be the latest open still waiting for its reveal.
                for (Request r : pending.values()) {
                    if (r.nonce != null && !r.verified && !r.code.isDone()
                            && (failed == null || r.openedAs > failed.openedAs)) {
                        failed = r;
                    }
                }
            }
            if (failed == null) return;
            pending.remove(failed.id);
        }
        failed.code.completeExceptionally(new IllegalStateException("taken".equals(reason)
                ? "Another device is already answering this request."
                : "The relay did not open this request (" + code(reason) + ")."));
    }

    private void rekeyDue(JsonNode node) {
        JsonNode list = node.get("devices");
        List<Device> devices = new ArrayList<>();
        int skipped = 0;
        if (list != null && list.isArray()) {
            for (JsonNode item : list) {
                String deviceId = text(item, "deviceId");
                byte[] publicKey = RelayMessages.bytes(item, "publicKey", Seal.KEY_BYTES);
                if (RelayMessages.isId(deviceId) && publicKey != null) {
                    devices.add(new Device(deviceId, publicKey));
                } else {
                    skipped++;
                }
            }
        }
        if (skipped > 0) Diag.info(RelayClient.TAG, "relay: re-key skips " + skipped + " malformed device(s)");
        boolean ready;
        synchronized (lock) {
            rekeyOwed = List.copyOf(devices);
            ready = reset != null;
        }
        if (ready) {
            client.later(this::rekeyNow, Duration.ZERO);
        } else {
            Diag.info(RelayClient.TAG, "relay: re-key due; waiting for the pilot");
        }
    }

    /** Resets the token and relay key, then seals the new pairing to each owed device and sends {@code rekeyed}. */
    private void rekeyNow() {
        List<Device> devices;
        Runnable path;
        synchronized (lock) {
            devices = rekeyOwed;
            path = reset;
            if (devices == null || path == null || closed) return;
            rekeyOwed = null;
        }
        try {
            path.run();
        } catch (RuntimeException broken) {
            Diag.warn(RelayClient.TAG, "relay: re-key reset failed (" + broken.getClass().getSimpleName() + ")");
            return;
        }
        byte[] pairing = pairing();
        if (pairing == null) {
            Diag.warn(RelayClient.TAG, "relay: re-key has no pairing token to seal; not sent");
            return;
        }
        List<Map.Entry<String, byte[]>> sealed = new ArrayList<>();
        for (Device device : devices) {
            try {
                sealed.add(Map.entry(device.id(), Seal.seal(device.publicKey(), pairing)));
            } catch (IllegalArgumentException unusable) {
                Diag.info(RelayClient.TAG, "relay: re-key skips device " + device.id() + " (unusable key)");
            }
        }
        if (client.sendControl(RelayMessages.rekeyed(sealed))) {
            Diag.info(RelayClient.TAG, "relay: re-keyed, sealed to " + sealed.size() + " device(s)");
        } else {
            Diag.info(RelayClient.TAG, "relay: rekeyed not sent (control socket down); the relay asks again");
        }
    }

    // ---- helpers ----

    /** {@code {"pcId":…,"t":…,"k":…}}: the pairing a QR carries, now; null when there is no token or id. */
    private byte[] pairing() {
        String pcId = store.relayId();
        String token = store.token();
        if (pcId == null || token == null || token.isBlank()) return null;
        ObjectNode out = JSON.createObjectNode();
        out.put("pcId", pcId);
        out.put("t", token);
        out.put("k", client.key());
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** {@code name} as the relay takes it: no control characters, trimmed, at most {@value #MAX_NAME} characters. */
    static String displayName(String name) {
        String clean = name == null ? "" : name.codePoints().filter(c -> !Character.isISOControl(c))
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString().strip();
        if (clean.length() > MAX_NAME) {
            int end = MAX_NAME;
            if (Character.isHighSurrogate(clean.charAt(end - 1))) end--;
            clean = clean.substring(0, end).strip();
        }
        return clean.isEmpty() ? "This PC" : clean;
    }

    private static boolean isName(String name) {
        return name != null && !name.isBlank() && name.length() <= MAX_NAME
                && name.codePoints().noneMatch(Character::isISOControl);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    /** A relay reason code fit for a log line or a message, or {@code "?"}. */
    private static String code(String value) {
        return value != null && CODE.matcher(value).matches() ? value : "?";
    }

    private static byte[] random32() {
        byte[] out = new byte[Seal.KEY_BYTES];
        RANDOM.nextBytes(out);
        return out;
    }
}

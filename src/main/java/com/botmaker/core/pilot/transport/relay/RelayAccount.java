// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.PairingStore;
import com.botmaker.core.pilot.account.PcAccount;
import com.botmaker.shared.Diag;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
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
 * ({@link #rekeyWith}), always, so a removal revokes. The new pairing is then sealed only to the listed devices that are
 * in this PC's trusted record ({@link PairingStore#trustedDevices}) with a byte-equal key, and sent as
 * {@code rekeyed} (possibly empty). The record holds what the PC learned itself: a join it verified and approved (which
 * may replace a key), or a {@code device} message over the encrypted pipe (a new id only, never a changed key, never
 * past {@link #MAX_TRUSTED}). After a re-key the record is exactly the devices sealed to. A relay that lists its own
 * key gets nothing. A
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
        /** The joining device, recorded as trusted once its join is verified and approved. */
        final String deviceId;
        final byte[] publicKey;
        final byte[] commit;
        final CompletableFuture<String> code = new CompletableFuture<>();
        /** This PC's nonce, once it opened the request. */
        byte[] nonce;
        /** The phone's reveal matched its commit: approving it may seal. */
        boolean verified;

        Request(String id, String deviceId, byte[] publicKey, byte[] commit) {
            this.id = id;
            this.deviceId = deviceId;
            this.publicKey = publicKey;
            this.commit = commit;
        }
    }

    /** Devices kept in the trusted record at most; the oldest goes first. */
    static final int MAX_TRUSTED = 10;

    /** A device a re-key seals to. */
    private record Device(String id, byte[] publicKey) {}

    private final RelayClient client;
    private final PairingStore store;
    private final SubmissionPublisher<JoinRequest> requests = new SubmissionPublisher<>();
    private final SubmissionPublisher<String> sent = new SubmissionPublisher<>();

    private final Object lock = new Object();
    // Guarded by lock.
    private final Map<String, Request> pending = new LinkedHashMap<>();
    private final Deque<CompletableFuture<ClaimResult>> claims = new ArrayDeque<>();
    /**
     * The request of the last {@code join-open} this PC sent, a refusal's included. The relay's error of a
     * {@code join-open} names no request; it answers the PC's messages in order, so an error is taken to answer this
     * one, and only while it still waits for its reveal.
     */
    private Request lastOpen;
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
    public Flow.Publisher<String> botsSent() {
        return sent;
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
            // Sent under the lock, so lastOpen names the join-open that went last.
            if (!client.sendControl(RelayMessages.joinOpen(requestId, nonce))) {
                return CompletableFuture.failedFuture(new IllegalStateException(RelayClient.UNREACHABLE));
            }
            request.nonce = nonce;
            lastOpen = request;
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
        // Verified against its commit and approved here: a device a later re-key may seal to.
        trust(request.deviceId, request.publicKey);
        Diag.info(RelayClient.TAG, "relay: join request " + requestId + " approved");
    }

    @Override
    public void refuse(String requestId) {
        Request request;
        synchronized (lock) {
            request = pending.remove(requestId);
            if (request == null) return;
            // Only the opener may answer: a request this PC never opened is opened first, in order on the socket.
            if (request.nonce == null) {
                request.nonce = random32();
                lastOpen = request;
                client.sendControl(RelayMessages.joinOpen(requestId, request.nonce));
            }
            client.sendControl(RelayMessages.refuse(requestId));
        }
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

    /**
     * A paired phone sent {@code device} over the encrypted pipe, which only a holder of the pairing can: a device id
     * new to the record is trusted for a later re-key (claimed or not), and the relay is told when this PC is claimed.
     * A pairing holder proves no identity, so the pipe never changes a recorded id's key and never evicts: a full
     * record takes nothing from it. False when nothing went to the relay.
     */
    boolean deviceOverPipe(String deviceId, byte[] publicKey, String idToken) {
        if (!RelayMessages.isId(deviceId)) return false;
        if (publicKey != null && publicKey.length == Seal.KEY_BYTES) trustNew(deviceId, publicKey);
        if (!claimed || idToken == null || idToken.isEmpty() || idToken.length() > MAX_ID_TOKEN) return false;
        return client.sendControl(RelayMessages.deviceApproved(deviceId, idToken));
    }

    /** The pipe's way in: only an id the record lacks, and only while it has room. */
    private void trustNew(String deviceId, byte[] publicKey) {
        synchronized (store) {
            Map<String, byte[]> record = store.trustedDevices();
            byte[] known = record.get(deviceId);
            if (known != null) {
                if (!MessageDigest.isEqual(known, publicKey)) {
                    Diag.warn(RelayClient.TAG, "relay: device " + deviceId + " sent another key over the pipe; ignored");
                }
                return;
            }
            if (record.size() >= MAX_TRUSTED) {
                Diag.info(RelayClient.TAG, "relay: device " + deviceId + " not trusted (record full)");
                return;
            }
            record.put(deviceId, publicKey.clone());
            store.trustedDevices(record);
        }
    }

    /**
     * A verified join a person approved: kept with its key, replacing a recorded one; when the record is full the oldest
     * entry makes room.
     */
    private void trust(String deviceId, byte[] publicKey) {
        synchronized (store) {
            Map<String, byte[]> record = store.trustedDevices();
            record.remove(deviceId);
            record.put(deviceId, publicKey.clone());
            while (record.size() > MAX_TRUSTED) record.remove(record.keySet().iterator().next());
            store.trustedDevices(record);
        }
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
            case "open-bot" -> {
                String repo = RelayMessages.field(text, "repo");
                if (repo != null && !repo.isBlank()) sent.submit(repo);
            }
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
        sent.close();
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
        String deviceId = text(node, "deviceId");
        if (!RelayMessages.isId(requestId) || !RelayMessages.isId(deviceId) || publicKey == null || commit == null
                || !isName(deviceName) || (pcId != null && store.relayId() != null && !pcId.equals(store.relayId()))) {
            Diag.info(RelayClient.TAG, "relay: a join request was malformed and ignored");
            return;
        }
        Request request = new Request(requestId, deviceId, publicKey, commit);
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
            if (RelayMessages.isId(requestId)) {
                failed = pending.get(requestId);
            } else {
                // No request named: the relay answers the PC's messages in order and a good open has no answer, so the
                // error is the last join-open's, and fails it only while that request still waits for its reveal (a
                // refusal's own open is no longer pending, and leaves every other open alone).
                Request last = lastOpen;
                failed = last != null && pending.get(last.id) == last && !last.verified && !last.code.isDone()
                        ? last : null;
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
        // The key every trusted phone holds now, and the ones before it a phone offline through earlier re-keys may
        // still hold: the new pairing carries proof under each, so a phone takes it from this PC only, never from the
        // relay (which keeps one waiting pairing per device: a missed one is replaced). Kept before the reset runs.
        List<String> oldKeys = keepOldKey(client.key());
        try {
            path.run();
        } catch (RuntimeException broken) {
            Diag.warn(RelayClient.TAG, "relay: re-key reset failed (" + broken.getClass().getSimpleName() + ")");
            return;
        }
        byte[] pairing = pairing(oldKeys);
        if (pairing == null) {
            Diag.warn(RelayClient.TAG, "relay: re-key has no pairing token to seal; not sent");
            return;
        }
        // Only to a device the PC learned itself, with the very same key: the relay's list alone could add its own.
        // The record then becomes exactly the devices sealed to, kept before rekeyed goes: one the relay left out is
        // forgotten, and comes back only by a new verified join or a device message made with the new pairing.
        List<Map.Entry<String, byte[]>> sealed = new ArrayList<>();
        synchronized (store) {
            Map<String, byte[]> trusted = store.trustedDevices();
            Map<String, byte[]> kept = new LinkedHashMap<>();
            for (Device device : devices) {
                byte[] known = trusted.get(device.id());
                if (known == null || !MessageDigest.isEqual(known, device.publicKey())) {
                    Diag.info(RelayClient.TAG, "relay: re-key skips device " + device.id() + " (not trusted by this PC)");
                    continue;
                }
                try {
                    sealed.add(Map.entry(device.id(), Seal.seal(device.publicKey(), pairing)));
                    kept.put(device.id(), known);
                } catch (IllegalArgumentException unusable) {
                    Diag.info(RelayClient.TAG, "relay: re-key skips device " + device.id() + " (unusable key)");
                }
            }
            store.trustedDevices(kept);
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
        return pairing(null);
    }

    /** How long an old relay key still proves a re-key: the relay's keep time for a waiting pairing. */
    static final Duration OLD_KEY_LIFE = Duration.ofDays(30);

    /**
     * Keeps {@code current} as the newest old relay key (replaced now), with the kept ones younger than
     * {@link #OLD_KEY_LIFE}, at most {@link PairingStore#MAX_OLD_KEYS}, no key twice; returns their keys, newest first.
     */
    private List<String> keepOldKey(String current) {
        long now = System.currentTimeMillis();
        List<PairingStore.OldKey> kept = new ArrayList<>();
        kept.add(new PairingStore.OldKey(current, now));
        synchronized (store) {
            for (PairingStore.OldKey old : store.oldRelayKeys()) {
                if (kept.size() == PairingStore.MAX_OLD_KEYS) break;
                if (now - old.replacedAt() > OLD_KEY_LIFE.toMillis()) continue;
                if (kept.stream().anyMatch(k -> k.key().equals(old.key()))) continue;
                kept.add(old);
            }
            store.oldRelayKeys(kept);
        }
        return kept.stream().map(PairingStore.OldKey::key).toList();
    }

    /**
     * The pairing, plus {@code auths} when {@code oldKeys} is given: newest first, the proof under each old key a
     * phone may hold that this new pairing comes from this PC (a re-key). A join pairing carries none.
     */
    private byte[] pairing(List<String> oldKeys) {
        String pcId = store.relayId();
        String token = store.token();
        if (pcId == null || token == null || token.isBlank()) return null;
        String key = client.key();
        ObjectNode out = JSON.createObjectNode();
        out.put("pcId", pcId);
        out.put("t", token);
        out.put("k", key);
        if (oldKeys != null) {
            var auths = out.putArray("auths");
            for (String oldKey : oldKeys) {
                try {
                    auths.add(rekeyAuth(oldKey, pcId, token, key));
                } catch (IllegalArgumentException unusable) {
                    // Not this PC's own base64url key: no proof under it; a phone holding it joins again.
                    Diag.warn(RelayClient.TAG, "relay: re-key old key unusable; no proof under it");
                }
            }
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * {@code base64url(HMAC-SHA256(HKDF-SHA256(raw(oldKey), salt empty, "botmaker-rekey-v1", 32),
     * pcId ‖ 0x00 ‖ t ‖ 0x00 ‖ k))}: {@code rekey-auth-golden.json} is the contract with the phone.
     */
    static String rekeyAuth(String oldKey, String pcId, String token, String key) {
        byte[] raw = Base64.getUrlDecoder().decode(oldKey);
        byte[] macKey = RelayCrypto.hkdf(raw, new byte[0], "botmaker-rekey-v1".getBytes(StandardCharsets.UTF_8), 32);
        byte[] message = (pcId + '\0' + token + '\0' + key).getBytes(StandardCharsets.UTF_8);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(macKey, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(message));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is missing from this JDK", e);
        }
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

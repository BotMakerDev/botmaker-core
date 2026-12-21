// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.PairingStore;
import com.botmaker.core.pilot.account.PcAccount;
import com.botmaker.core.pilot.transport.RelayTransport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The PC's account flow over its control socket, against {@link FakeRelay}: claim, join requests answered with the
 * commit-then-reveal check code, the pairing sealed to an approved phone, and the re-key a removal asks for.
 */
class PcAccountTest {

    private static final RelayClient.Timing FAST = new RelayClient.Timing(Duration.ofMillis(200),
            Duration.ofMillis(10), Duration.ofMillis(40), 10, Duration.ofSeconds(5));
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder UNB64 = Base64.getUrlDecoder();

    private FakeRelay relay;
    private EchoPilot pilot;
    private RelayTransport transport;
    private PairingStore store;
    private String pcId;
    private PcAccount account;
    private final BlockingQueue<PcAccount.JoinRequest> heard = new LinkedBlockingQueue<>();

    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path dir;

    /** The kept preferences, a file as on a real PC, so a restart reads what the last run wrote. */
    private java.nio.file.Path file() {
        return dir.resolve(com.botmaker.core.pilot.PilotPreferences.NAME);
    }

    @BeforeEach
    void setUp() throws Exception {
        relay = FakeRelay.start();
        pilot = new EchoPilot();
        store = com.botmaker.core.pilot.PilotPreferences.in(file());
        store.token("token-one");
        openTransport();
    }

    /** A relay transport on {@link #store}, open, with its account listened to. */
    private void openTransport() {
        transport = new RelayTransport(relay.base(), store, FAST);
        assertTrue(transport.open(pilot.port()).ok());
        pcId = store.relayId();
        transport.pairingLink("", store.token()); // mints the relay key, as the shown pairing link does
        account = transport.account();
        account.joinRequests().subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            @Override public void onNext(PcAccount.JoinRequest item) { heard.add(item); }
            @Override public void onError(Throwable t) { }
            @Override public void onComplete() { }
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        transport.close();
        pilot.close();
        relay.close();
    }

    // ---- helpers ----

    private static byte[] random32() {
        byte[] out = new byte[32];
        RANDOM.nextBytes(out);
        return out;
    }

    private static String id() {
        String alphabet = "abcdefghijklmnopqrstuvwxyz234567";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 26; i++) out.append(alphabet.charAt(RANDOM.nextInt(32)));
        return out.toString();
    }

    /** A joining phone: its device key and the salt it commits with. */
    private record Joiner(KeyPair keys, byte[] pub, byte[] salt, String requestId, String deviceId) {
        static Joiner make() {
            KeyPair keys = Seal.deviceKeys();
            return new Joiner(keys, Seal.rawPublic(keys.getPublic()), random32(), id(), id());
        }

        byte[] commit() {
            return Seal.commit(pub, salt);
        }
    }

    private void tellJoinRequest(Joiner j, byte[] commit) throws InterruptedException {
        relay.tell(pcId, "{\"type\":\"join-request\",\"v\":1,\"requestId\":\"" + j.requestId() + "\",\"pcId\":\"" + pcId
                + "\",\"deviceId\":\"" + j.deviceId() + "\",\"deviceName\":\"Pixel 8\",\"publicKey\":\""
                + B64.encodeToString(j.pub()) + "\",\"commit\":\"" + B64.encodeToString(commit) + "\"}");
        PcAccount.JoinRequest request = heard.poll(10, TimeUnit.SECONDS);
        assertNotNull(request, "the join request reaches the PC's listeners");
        assertEquals(new PcAccount.JoinRequest(j.requestId(), "Pixel 8"), request);
    }

    private void tellReveal(Joiner j, byte[] salt) {
        relay.tell(pcId, "{\"type\":\"join-reveal\",\"v\":1,\"requestId\":\"" + j.requestId() + "\",\"salt\":\""
                + B64.encodeToString(salt) + "\"}");
    }

    /** Opens {@code j}'s request; returns the code future and the nonce the PC sent. */
    private CompletableFuture<String> open(Joiner j, byte[][] nonceOut) throws Exception {
        CompletableFuture<String> code = account.open(j.requestId());
        String joinOpen = relay.nextAccount("join-open");
        assertNotNull(joinOpen, "join-open sent");
        JsonNode node = JSON.readTree(joinOpen);
        assertEquals(j.requestId(), node.path("requestId").asText());
        nonceOut[0] = UNB64.decode(node.path("nonce").asText());
        assertEquals(32, nonceOut[0].length);
        return code;
    }

    /** The whole trusted join: request, open, a matching reveal, approve. Returns the approve message. */
    private String approveJoin(Joiner j) throws Exception {
        tellJoinRequest(j, j.commit());
        byte[][] nonce = new byte[1][];
        CompletableFuture<String> code = open(j, nonce);
        tellReveal(j, j.salt());
        code.get(10, TimeUnit.SECONDS);
        account.approve(j.requestId());
        String approve = relay.nextAccount("approve");
        assertNotNull(approve);
        return approve;
    }

    private void tellRekeyDue(String... idAndKey) {
        StringBuilder devices = new StringBuilder();
        for (int i = 0; i < idAndKey.length; i += 2) {
            if (i > 0) devices.append(',');
            devices.append("{\"deviceId\":\"").append(idAndKey[i]).append("\",\"publicKey\":\"").append(idAndKey[i + 1])
                    .append("\"}");
        }
        relay.tell(pcId, "{\"type\":\"rekey-due\",\"v\":1,\"devices\":[" + devices + "]}");
    }

    /** The device ids a {@code rekeyed} sealed to. */
    private static List<String> sealedTo(String rekeyed) throws Exception {
        List<String> ids = new ArrayList<>();
        for (JsonNode entry : JSON.readTree(rekeyed).path("sealed")) ids.add(entry.path("deviceId").asText());
        return ids;
    }

    private static JsonNode opened(KeyPair keys, String sealedB64) throws Exception {
        byte[] plain = Seal.open(keys.getPrivate(), Seal.rawPublic(keys.getPublic()), UNB64.decode(sealedB64));
        return JSON.readTree(new String(plain, StandardCharsets.UTF_8));
    }

    // ---- a bot sent from the website ----

    @Test
    void openBotReachesTheSentListeners() throws Exception {
        BlockingQueue<String> sent = new LinkedBlockingQueue<>();
        account.botsSent().subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            @Override public void onNext(String repo) { sent.add(repo); }
            @Override public void onError(Throwable t) { }
            @Override public void onComplete() { }
        });

        relay.tell(pcId, "{\"type\":\"open-bot\",\"v\":1,\"repo\":\"\"}");
        relay.tell(pcId, "{\"type\":\"open-bot\",\"v\":1,\"repo\":\"LiQiyeDev/SwordXStaff\"}");

        assertEquals("LiQiyeDev/SwordXStaff", sent.poll(10, TimeUnit.SECONDS), "a blank repo is passed on as nothing");
    }

    // ---- claim ----

    @Test
    void claimSendsTokenAndNameAndCompletesClaimed() throws Exception {
        PcAccount.ClaimResult result = account.claim("id-token", "Desk PC").get(10, TimeUnit.SECONDS);

        assertEquals(PcAccount.ClaimResult.CLAIMED, result);
        JsonNode claim = JSON.readTree(relay.nextAccount("claim"));
        assertEquals("id-token", claim.path("idToken").asText());
        assertEquals("Desk PC", claim.path("name").asText());
        assertEquals(1, claim.path("v").asInt());
    }

    @Test
    void claimRefusedOwnedCompletesOwned() throws Exception {
        relay.claimAnswer = "{\"type\":\"claim-refused\",\"v\":1,\"reason\":\"owned\"}";

        assertEquals(PcAccount.ClaimResult.OWNED, account.claim("id-token", "Desk PC").get(10, TimeUnit.SECONDS));
    }

    @Test
    void releaseSendsRelease() throws Exception {
        account.release();

        assertNotNull(relay.nextAccount("release"));
    }

    // ---- join: commit then reveal ----

    @Test
    void openVerifiesCommitBeforeCode() throws Exception {
        Joiner j = Joiner.make();
        tellJoinRequest(j, j.commit());
        byte[][] nonce = new byte[1][];

        CompletableFuture<String> code = open(j, nonce);
        Thread.sleep(200);
        assertFalse(code.isDone(), "no code before the joiner revealed its salt");

        tellReveal(j, j.salt());

        assertEquals(Seal.checkCode(j.pub(), j.salt(), nonce[0]), code.get(10, TimeUnit.SECONDS));
    }

    @Test
    void approveSealsPairingToRequester() throws Exception {
        Joiner j = Joiner.make();
        tellJoinRequest(j, j.commit());
        byte[][] nonce = new byte[1][];
        CompletableFuture<String> code = open(j, nonce);
        tellReveal(j, j.salt());
        code.get(10, TimeUnit.SECONDS);

        account.approve(j.requestId());

        JsonNode approve = JSON.readTree(relay.nextAccount("approve"));
        assertEquals(j.requestId(), approve.path("requestId").asText());
        JsonNode pairing = opened(j.keys(), approve.path("sealed").asText());
        assertEquals(pcId, pairing.path("pcId").asText());
        assertEquals("token-one", pairing.path("t").asText());
        assertEquals(store.relayKey(), pairing.path("k").asText());
        assertTrue(pairing.path("auth").isMissingNode(), "a join pairing carries no re-key proof");
        assertTrue(pairing.path("auths").isMissingNode(), "a join pairing carries no re-key proof");
    }

    @Test
    void commitMismatchRefusesAndFails() throws Exception {
        Joiner j = Joiner.make();
        tellJoinRequest(j, j.commit());
        byte[][] nonce = new byte[1][];
        CompletableFuture<String> code = open(j, nonce);

        tellReveal(j, random32()); // a salt the commit was not made with: a swapped key

        assertThrows(ExecutionException.class, () -> code.get(10, TimeUnit.SECONDS));
        JsonNode refuse = JSON.readTree(relay.nextAccount("refuse"));
        assertEquals(j.requestId(), refuse.path("requestId").asText());
        assertThrows(IllegalStateException.class, () -> account.approve(j.requestId()));
        assertFalse(relay.accountTexts.stream().anyMatch(t -> t.contains("\"approve\"")), "nothing sealed was sent");
    }

    @Test
    void approveWithoutVerifiedRevealSendsNothing() throws Exception {
        Joiner j = Joiner.make();
        tellJoinRequest(j, j.commit());

        assertThrows(IllegalStateException.class, () -> account.approve(j.requestId()), "not opened");
        byte[][] nonce = new byte[1][];
        open(j, nonce);
        assertThrows(IllegalStateException.class, () -> account.approve(j.requestId()), "opened, not revealed");

        Thread.sleep(200);
        assertNull(relay.nextAccountNow("approve"), "nothing sealed was sent");
    }

    @Test
    void refuseSendsJoinOpenFirst() throws Exception {
        Joiner j = Joiner.make();
        tellJoinRequest(j, j.commit());

        account.refuse(j.requestId());

        String first = relay.accountTexts.poll(10, TimeUnit.SECONDS);
        String second = relay.accountTexts.poll(10, TimeUnit.SECONDS);
        assertNotNull(first);
        assertNotNull(second);
        assertEquals("join-open", JSON.readTree(first).path("type").asText(), "the PC opens before it answers");
        assertEquals(j.requestId(), JSON.readTree(first).path("requestId").asText());
        assertEquals("refuse", JSON.readTree(second).path("type").asText());
        assertEquals(j.requestId(), JSON.readTree(second).path("requestId").asText());
    }

    @Test
    void refuseAfterOpenSendsOnlyRefuse() throws Exception {
        Joiner j = Joiner.make();
        tellJoinRequest(j, j.commit());
        byte[][] nonce = new byte[1][];
        CompletableFuture<String> code = open(j, nonce);

        account.refuse(j.requestId());

        String next = relay.accountTexts.poll(10, TimeUnit.SECONDS);
        assertEquals("refuse", JSON.readTree(next).path("type").asText());
        assertThrows(ExecutionException.class, () -> code.get(10, TimeUnit.SECONDS), "a refused request has no code");
    }

    @Test
    void takenOpenFails() throws Exception {
        Joiner j = Joiner.make();
        tellJoinRequest(j, j.commit());
        byte[][] nonce = new byte[1][];
        CompletableFuture<String> code = open(j, nonce);

        relay.tell(pcId, "{\"type\":\"error\",\"v\":1,\"of\":\"join-open\",\"reason\":\"taken\"}");

        assertThrows(ExecutionException.class, () -> code.get(10, TimeUnit.SECONDS));
    }

    @Test
    void openOfUnknownRequestFails() {
        assertThrows(ExecutionException.class, () -> account.open(id()).get(5, TimeUnit.SECONDS));
    }

    // ---- re-key ----

    @Test
    void rekeyDueResetsTokenAndSealsToRemainingDevices() throws Exception {
        String oldKey = store.relayKey();
        // The existing token reset, as the Pilot runs it: a new token, no relay key (minted again), the relay told.
        transport.rekeyWith(() -> {
            store.relayKey(null);
            store.token("token-two");
            transport.tokenReset();
        });
        Joiner a = Joiner.make();
        Joiner b = Joiner.make();
        approveJoin(a);
        approveJoin(b);

        tellRekeyDue(a.deviceId(), B64.encodeToString(a.pub()), b.deviceId(), B64.encodeToString(b.pub()));

        String rekeyed = relay.nextAccount("rekeyed");
        assertNotNull(rekeyed, "rekeyed sent");
        JsonNode sealed = JSON.readTree(rekeyed).path("sealed");
        assertEquals(2, sealed.size());
        String newKey = store.relayKey();
        assertNotNull(newKey);
        assertNotEquals(oldKey, newKey, "the relay key changed");
        List<String> seen = new ArrayList<>();
        for (JsonNode entry : sealed) {
            String deviceId = entry.path("deviceId").asText();
            Joiner to = deviceId.equals(a.deviceId()) ? a : b;
            JsonNode pairing = opened(to.keys(), entry.path("blob").asText());
            assertEquals(pcId, pairing.path("pcId").asText());
            assertEquals("token-two", pairing.path("t").asText());
            assertEquals(newKey, pairing.path("k").asText());
            seen.add(deviceId);
        }
        assertTrue(seen.containsAll(List.of(a.deviceId(), b.deviceId())));
        assertTrue(relay.forgetPushes(pcId) >= 1, "the token reset path ran: the relay forgets the push registrations");
    }

    @Test
    void rekeyAuthMatchesGolden() throws Exception {
        JsonNode golden;
        try (var in = PcAccountTest.class.getResourceAsStream("/rekey-auth-golden.json")) {
            golden = JSON.readTree(in);
        }
        assertEquals(golden.path("auth").asText(), RelayAccount.rekeyAuth(golden.path("oldK").asText(),
                golden.path("pcId").asText(), golden.path("t").asText(), golden.path("k").asText()));
    }

    @Test
    void rekeyPairingCarriesAuth() throws Exception {
        Joiner a = Joiner.make();
        approveJoin(a);
        String oldKey = store.relayKey();
        assertNotNull(oldKey, "the phone holds this key from its join");
        transport.rekeyWith(() -> {
            store.relayKey(null);
            store.token("token-auth");
        });

        tellRekeyDue(a.deviceId(), B64.encodeToString(a.pub()));

        JsonNode entry = JSON.readTree(relay.nextAccount("rekeyed")).path("sealed").get(0);
        JsonNode pairing = opened(a.keys(), entry.path("blob").asText());
        String newKey = store.relayKey();
        assertNotEquals(oldKey, newKey);
        assertEquals("token-auth", pairing.path("t").asText());
        assertEquals(newKey, pairing.path("k").asText());
        assertTrue(pairing.path("auth").isMissingNode(), "the single auth field is gone");
        assertEquals(RelayAccount.rekeyAuth(oldKey, pcId, "token-auth", newKey), pairing.path("auths").path(0).asText(),
                "proof under the old key the phone holds");
    }

    /**
     * Runs one re-key of {@code a} (a new token {@code token-<n>} and a new relay key) and returns the pairing it
     * sealed to {@code a}.
     */
    private JsonNode rekeyOnce(Joiner a, int n) throws Exception {
        tellRekeyDue(a.deviceId(), B64.encodeToString(a.pub()));
        JsonNode entry = JSON.readTree(relay.nextAccount("rekeyed")).path("sealed").get(0);
        JsonNode pairing = opened(a.keys(), entry.path("blob").asText());
        assertEquals("token-" + n, pairing.path("t").asText());
        return pairing;
    }

    /** A reset path that mints a new relay key and the token {@code token-<n>}, n counting from 1. */
    private void resetWithNewKeys() {
        int[] n = {0};
        transport.rekeyWith(() -> {
            store.relayKey(null);
            store.token("token-" + (++n[0]));
        });
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode item : array) out.add(item.asText());
        return out;
    }

    @Test
    void rekeyCarriesAuthsForKeptKeys() throws Exception {
        Joiner a = Joiner.make();
        approveJoin(a);
        resetWithNewKeys();
        List<String> keys = new ArrayList<>(List.of(store.relayKey()));
        JsonNode pairing = null;
        for (int n = 1; n <= 3; n++) {
            pairing = rekeyOnce(a, n);
            keys.add(store.relayKey());
        }
        // keys: k0 (the join's), k1, k2, k3 (current). The third pairing proves under k2, k1, k0, newest first.
        List<String> auths = texts(pairing.path("auths"));
        assertEquals(3, auths.size());
        String k3 = keys.get(3);
        assertEquals(k3, pairing.path("k").asText());
        for (int i = 0; i < 3; i++) {
            assertEquals(RelayAccount.rekeyAuth(keys.get(2 - i), pcId, "token-3", k3), auths.get(i), "entry " + i);
        }
    }

    @Test
    void keptKeysCapAt4() throws Exception {
        Joiner a = Joiner.make();
        approveJoin(a);
        resetWithNewKeys();
        List<String> keys = new ArrayList<>(List.of(store.relayKey()));
        JsonNode pairing = null;
        for (int n = 1; n <= 6; n++) {
            pairing = rekeyOnce(a, n);
            keys.add(store.relayKey());
        }
        List<String> auths = texts(pairing.path("auths"));
        assertEquals(4, auths.size(), "only the last 4 old keys prove");
        for (int i = 0; i < 4; i++) {
            assertEquals(RelayAccount.rekeyAuth(keys.get(5 - i), pcId, "token-6", keys.get(6)), auths.get(i));
        }
        assertEquals(List.of(keys.get(5), keys.get(4), keys.get(3), keys.get(2)),
                store.oldRelayKeys().stream().map(PairingStore.OldKey::key).toList(), "4 kept, newest first");
    }

    @Test
    void keptKeysExpireAfter30Days() throws Exception {
        Joiner a = Joiner.make();
        approveJoin(a);
        long now = System.currentTimeMillis();
        String fresh = B64.encodeToString(new byte[32]);
        byte[] staleRaw = new byte[32];
        staleRaw[0] = 1;
        String stale = B64.encodeToString(staleRaw);
        store.oldRelayKeys(List.of(new PairingStore.OldKey(fresh, now - Duration.ofDays(29).toMillis()),
                new PairingStore.OldKey(stale, now - Duration.ofDays(31).toMillis())));
        String held = store.relayKey();
        resetWithNewKeys();

        JsonNode pairing = rekeyOnce(a, 1);

        String k = store.relayKey();
        assertEquals(List.of(RelayAccount.rekeyAuth(held, pcId, "token-1", k),
                RelayAccount.rekeyAuth(fresh, pcId, "token-1", k)), texts(pairing.path("auths")),
                "the key replaced more than 30 days ago no longer proves");
        assertEquals(List.of(held, fresh), store.oldRelayKeys().stream().map(PairingStore.OldKey::key).toList());
    }

    @Test
    void keptKeysSurviveRestart() throws Exception {
        Joiner a = Joiner.make();
        approveJoin(a);
        String k0 = store.relayKey();
        resetWithNewKeys();
        rekeyOnce(a, 1);
        transport.close();

        store = com.botmaker.core.pilot.PilotPreferences.in(file()); // a new core reads the same file
        assertEquals(List.of(k0), store.oldRelayKeys().stream().map(PairingStore.OldKey::key).toList());
        openTransport();
        String k1 = store.relayKey();
        transport.rekeyWith(() -> {
            store.relayKey(null);
            store.token("token-2");
        });
        JsonNode pairing = rekeyOnce(a, 2);
        String k2 = store.relayKey();
        assertEquals(List.of(RelayAccount.rekeyAuth(k1, pcId, "token-2", k2),
                RelayAccount.rekeyAuth(k0, pcId, "token-2", k2)), texts(pairing.path("auths")));
    }

    @Test
    void oldKeyNeverPrinted() {
        String key = B64.encodeToString(new byte[32]);
        assertFalse(new PairingStore.OldKey(key, 1L).toString().contains(key), "a kept key is a secret");
    }

    @Test
    void rekeyDueBeforeTheResetIsReadyWaitsForIt() throws Exception {
        Joiner a = Joiner.make();
        approveJoin(a);
        tellRekeyDue(a.deviceId(), B64.encodeToString(a.pub()));
        Thread.sleep(300);
        assertNull(relay.nextAccountNow("rekeyed"), "no reset path yet: nothing sealed with the old pairing");

        transport.rekeyWith(() -> {
            store.relayKey(null);
            store.token("token-three");
        });

        JsonNode entry = JSON.readTree(relay.nextAccount("rekeyed")).path("sealed").get(0);
        assertEquals("token-three", opened(a.keys(), entry.path("blob").asText()).path("t").asText());
    }

    @Test
    void rekeyDueWithNoDevicesStillSendsRekeyed() throws Exception {
        transport.rekeyWith(() -> store.token("token-four"));

        relay.tell(pcId, "{\"type\":\"rekey-due\",\"v\":1,\"devices\":[]}");

        JsonNode rekeyed = JSON.readTree(relay.nextAccount("rekeyed"));
        assertEquals(0, rekeyed.path("sealed").size(), "the relay's gate opens on rekeyed, even for no device");
    }

    // ---- re-key seals only to devices the PC trusts (fix round 1, S1) ----

    @Test
    void approvedJoinIsRecorded() throws Exception {
        Joiner a = Joiner.make();

        approveJoin(a);

        assertArrayEquals(a.pub(), store.trustedDevices().get(a.deviceId()), "a verified, approved join is trusted");
    }

    @Test
    void refusedOrMismatchedJoinIsNotRecorded() throws Exception {
        Joiner a = Joiner.make();
        tellJoinRequest(a, a.commit());
        byte[][] nonce = new byte[1][];
        CompletableFuture<String> code = open(a, nonce);
        tellReveal(a, random32());
        assertThrows(ExecutionException.class, () -> code.get(10, TimeUnit.SECONDS));

        assertFalse(store.trustedDevices().containsKey(a.deviceId()));
    }

    @Test
    void rekeySealsOnlyToRecordedDevices() throws Exception {
        transport.rekeyWith(() -> store.token("token-five"));
        Joiner known = Joiner.make();
        Joiner stranger = Joiner.make(); // the relay's own key, slipped into the list
        approveJoin(known);

        tellRekeyDue(known.deviceId(), B64.encodeToString(known.pub()),
                stranger.deviceId(), B64.encodeToString(stranger.pub()));

        String rekeyed = relay.nextAccount("rekeyed");
        assertNotNull(rekeyed, "rekeyed is sent, with what could be sealed");
        assertEquals(List.of(known.deviceId()), sealedTo(rekeyed), "a device the PC never trusted gets nothing");
    }

    @Test
    void rekeySkipsRecordedIdWithDifferentKey() throws Exception {
        transport.rekeyWith(() -> store.token("token-six"));
        Joiner known = Joiner.make();
        Joiner swapped = Joiner.make();
        approveJoin(known);

        tellRekeyDue(known.deviceId(), B64.encodeToString(swapped.pub())); // the trusted id, another key

        String rekeyed = relay.nextAccount("rekeyed");
        assertNotNull(rekeyed);
        assertEquals(List.of(), sealedTo(rekeyed), "a trusted id under another key is not sealed to");
        assertEquals("token-six", store.token(), "the reset still ran: a removal always revokes");
    }

    @Test
    void recordSurvivesRestart() throws Exception {
        Joiner a = Joiner.make();
        approveJoin(a);
        transport.close();

        store = com.botmaker.core.pilot.PilotPreferences.in(file()); // a new core reads the same file
        assertArrayEquals(a.pub(), store.trustedDevices().get(a.deviceId()));
        openTransport();
        transport.rekeyWith(() -> store.token("token-seven"));
        tellRekeyDue(a.deviceId(), B64.encodeToString(a.pub()));

        String rekeyed = relay.nextAccount("rekeyed");
        assertEquals(List.of(a.deviceId()), sealedTo(rekeyed));
        JsonNode entry = JSON.readTree(rekeyed).path("sealed").get(0);
        assertEquals("token-seven", opened(a.keys(), entry.path("blob").asText()).path("t").asText());
    }

    @Test
    void tokenResetKeepsTheRecord() throws Exception {
        Joiner a = Joiner.make();
        approveJoin(a);

        store.relayKey(null);
        store.token("token-eight");
        transport.tokenReset();

        assertTrue(store.trustedDevices().containsKey(a.deviceId()));
    }

    // ---- the pipe cannot rewrite trust; a re-key prunes the record (fix round 2, S2, S3) ----

    private RelayAccount relayAccount() {
        return (RelayAccount) transport.account();
    }

    @Test
    void pipeDeviceDoesNotOverwriteRecordedKey() throws Exception {
        Joiner a = Joiner.make();
        approveJoin(a);
        byte[] other = Seal.rawPublic(Seal.deviceKeys().getPublic());

        relayAccount().deviceOverPipe(a.deviceId(), other, "tok");

        assertArrayEquals(a.pub(), store.trustedDevices().get(a.deviceId()), "a pairing holder cannot swap a key");
    }

    @Test
    void pipeDeviceRefusedWhenRecordFull() throws Exception {
        java.util.Map<String, byte[]> full = new java.util.LinkedHashMap<>();
        for (int i = 0; i < RelayAccount.MAX_TRUSTED; i++) full.put(id(), random32());
        store.trustedDevices(full);
        String newcomer = id();

        relayAccount().deviceOverPipe(newcomer, random32(), "tok");

        java.util.Map<String, byte[]> after = store.trustedDevices();
        assertEquals(10, RelayAccount.MAX_TRUSTED, "the account's device cap");
        assertFalse(after.containsKey(newcomer), "a full record takes no device from the pipe");
        assertEquals(full.keySet(), after.keySet(), "and evicts none");
    }

    @Test
    void pipeDeviceRecordedWhenNew() throws Exception {
        String deviceId = id();
        byte[] key = random32();

        relayAccount().deviceOverPipe(deviceId, key, "tok");

        assertArrayEquals(key, store.trustedDevices().get(deviceId));
    }

    @Test
    void approveMayOverwriteRecordedKey() throws Exception {
        Joiner a = Joiner.make();
        relayAccount().deviceOverPipe(a.deviceId(), random32(), "tok");

        approveJoin(a); // verified against its commit and approved by a person

        assertArrayEquals(a.pub(), store.trustedDevices().get(a.deviceId()));
    }

    @Test
    void rekeyReplacesRecordWithSealedSet() throws Exception {
        transport.rekeyWith(() -> store.token("token-nine"));
        Joiner kept = Joiner.make();
        Joiner leftOut = Joiner.make();     // the relay no longer lists it
        Joiner swapped = Joiner.make();     // listed under another key
        approveJoin(kept);
        approveJoin(leftOut);
        approveJoin(swapped);

        tellRekeyDue(kept.deviceId(), B64.encodeToString(kept.pub()),
                swapped.deviceId(), B64.encodeToString(random32()));

        String rekeyed = relay.nextAccount("rekeyed");
        assertEquals(List.of(kept.deviceId()), sealedTo(rekeyed));
        assertEquals(java.util.Set.of(kept.deviceId()), store.trustedDevices().keySet(),
                "the record is exactly what was sealed to");
    }

    // ---- join-open error attribution (fix round 1, I1) ----

    @Test
    void refuseThenJoinOpenErrorDoesNotFailOtherOpen() throws Exception {
        Joiner healthy = Joiner.make();
        Joiner other = Joiner.make();
        tellJoinRequest(healthy, healthy.commit());
        tellJoinRequest(other, other.commit());
        byte[][] nonce = new byte[1][];
        CompletableFuture<String> code = open(healthy, nonce);

        account.refuse(other.requestId()); // join-open, then refuse: the relay may answer that join-open with an error
        assertNotNull(relay.nextAccount("refuse"));
        relay.tell(pcId, "{\"type\":\"error\",\"v\":1,\"of\":\"join-open\",\"reason\":\"taken\"}");
        Thread.sleep(300);

        assertFalse(code.isDone(), "the error answered the refused request's open, not the healthy one");
        tellReveal(healthy, healthy.salt());
        assertEquals(Seal.checkCode(healthy.pub(), healthy.salt(), nonce[0]), code.get(10, TimeUnit.SECONDS));
    }

    @Test
    void joinOpenErrorWithRequestIdFailsThatRequest() throws Exception {
        Joiner first = Joiner.make();
        Joiner second = Joiner.make();
        tellJoinRequest(first, first.commit());
        tellJoinRequest(second, second.commit());
        byte[][] nonce = new byte[1][];
        CompletableFuture<String> firstCode = open(first, nonce);
        CompletableFuture<String> secondCode = open(second, nonce);

        relay.tell(pcId, "{\"type\":\"error\",\"v\":1,\"of\":\"join-open\",\"reason\":\"taken\",\"requestId\":\""
                + first.requestId() + "\"}");

        assertThrows(ExecutionException.class, () -> firstCode.get(10, TimeUnit.SECONDS));
        assertFalse(secondCode.isDone());
    }
}

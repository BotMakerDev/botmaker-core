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

    @BeforeEach
    void setUp() throws Exception {
        relay = FakeRelay.start();
        pilot = new EchoPilot();
        store = PairingStore.inMemory();
        store.token("token-one");
        transport = new RelayTransport(relay.base(), store, FAST);
        assertTrue(transport.open(pilot.port()).ok());
        pcId = store.relayId();
        transport.pairingLink("", "token-one"); // mints the relay key, as the shown pairing link does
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

    private static JsonNode opened(KeyPair keys, String sealedB64) throws Exception {
        byte[] plain = Seal.open(keys.getPrivate(), Seal.rawPublic(keys.getPublic()), UNB64.decode(sealedB64));
        return JSON.readTree(new String(plain, StandardCharsets.UTF_8));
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

        relay.tell(pcId, "{\"type\":\"rekey-due\",\"v\":1,\"devices\":[{\"deviceId\":\"" + a.deviceId()
                + "\",\"publicKey\":\"" + B64.encodeToString(a.pub()) + "\"},{\"deviceId\":\"" + b.deviceId()
                + "\",\"publicKey\":\"" + B64.encodeToString(b.pub()) + "\"}]}");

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
    void rekeyDueBeforeTheResetIsReadyWaitsForIt() throws Exception {
        Joiner a = Joiner.make();
        relay.tell(pcId, "{\"type\":\"rekey-due\",\"v\":1,\"devices\":[{\"deviceId\":\"" + a.deviceId()
                + "\",\"publicKey\":\"" + B64.encodeToString(a.pub()) + "\"}]}");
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
}

// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.edit.EditResult;
import com.botmaker.core.pilot.account.AccountDevice;
import com.botmaker.core.pilot.account.AccountNote;
import com.botmaker.core.pilot.account.BotOffer;
import com.botmaker.core.pilot.account.BotOffers;
import com.botmaker.core.pilot.account.PcAccount;
import com.botmaker.core.sharing.GalleryEntry;
import com.botmaker.core.sharing.PublisherRank;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The core's account asks over a stand-in {@link PcAccount}: what each answers, and what it tells the asking client. */
class AccountAsksTest {

    /** A PC account that answers as the test sets it, and records what it was asked. */
    private static final class FakeAccount implements PcAccount {
        final SubmissionPublisher<JoinRequest> requests = new SubmissionPublisher<>();
        final SubmissionPublisher<String> sent = new SubmissionPublisher<>();
        final List<String> asked = new ArrayList<>();
        volatile CompletableFuture<ClaimResult> claim = CompletableFuture.completedFuture(ClaimResult.CLAIMED);
        volatile CompletableFuture<String> code = new CompletableFuture<>();
        volatile RuntimeException approveFails;

        @Override
        public CompletableFuture<ClaimResult> claim(String idToken, String pcName) {
            asked.add("claim " + idToken + " " + pcName);
            return claim;
        }

        @Override
        public void release() {
            asked.add("release");
        }

        @Override
        public Flow.Publisher<JoinRequest> joinRequests() {
            return requests;
        }

        @Override
        public Flow.Publisher<String> botsSent() {
            return sent;
        }

        @Override
        public CompletableFuture<String> open(String requestId) {
            asked.add("open " + requestId);
            return code;
        }

        @Override
        public void approve(String requestId) {
            asked.add("approve " + requestId);
            if (approveFails != null) throw approveFails;
        }

        @Override
        public void refuse(String requestId) {
            asked.add("refuse " + requestId);
        }
    }

    /** The relay's account socket as Studio uses it, answering what the test sets. */
    private static final class FakeDevices implements AccountAsks.Devices {
        volatile CompletableFuture<List<AccountDevice>> answer = CompletableFuture.completedFuture(List.of());
        final List<String> asked = new ArrayList<>();

        @Override
        public CompletableFuture<List<AccountDevice>> list(String idToken) {
            asked.add("devices " + idToken);
            return answer;
        }

        @Override
        public CompletableFuture<List<AccountDevice>> remove(String idToken, String deviceId) {
            asked.add("remove " + idToken + " " + deviceId);
            return answer;
        }
    }

    private final FakeAccount account = new FakeAccount();
    private final AtomicReference<PcAccount> current = new AtomicReference<>(account);
    private final FakeDevices devices = new FakeDevices();
    private final AccountAsks asks = new AccountAsks(() -> Optional.ofNullable(current.get()), devices);
    private final BlockingQueue<AccountNote> told = new LinkedBlockingQueue<>();

    @Test
    void claimSaysTheRelaysVerdict() {
        assertInstanceOf(EditResult.Accepted.class, asks.claim("id-1", "Desk PC"));
        assertEquals(List.of("claim id-1 Desk PC"), account.asked);

        account.claim = CompletableFuture.completedFuture(PcAccount.ClaimResult.OWNED);
        EditResult owned = asks.claim("id-1", "Desk PC");
        assertTrue(((EditResult.Refused) owned).reason().contains("Another BotMaker account owns this PC"));

        account.claim = CompletableFuture.completedFuture(PcAccount.ClaimResult.BAD_TOKEN);
        assertTrue(((EditResult.Refused) asks.claim("id-1", "Desk PC")).reason().contains("sign in again"));

        account.claim = CompletableFuture.failedFuture(new IllegalStateException("The relay is unreachable."));
        assertEquals("The relay is unreachable.", ((EditResult.Refused) asks.claim("id-1", "Desk PC")).reason());
    }

    @Test
    void withoutTheRelayNothingIsAsked() {
        current.set(null);

        EditResult refused = asks.claim("id-1", "Desk PC");

        assertTrue(((EditResult.Refused) refused).reason().contains("over BotMaker's relay"));
        assertInstanceOf(EditResult.Refused.class, asks.open("r1", told::add));
        assertInstanceOf(EditResult.Refused.class, asks.release());
    }

    @Test
    void openTellsTheCheckCodeOnceItArrives() throws Exception {
        assertInstanceOf(EditResult.Accepted.class, asks.open("r1", told::add));
        assertNull(told.poll(100, TimeUnit.MILLISECONDS), "no code before the phone revealed");

        account.code.complete("042137");

        assertEquals(new AccountNote.CheckCode("r1", "042137"), told.poll(5, TimeUnit.SECONDS));
    }

    @Test
    void aFailedOpenIsToldWithoutACode() throws Exception {
        asks.open("r1", told::add);

        account.code.completeExceptionally(new IllegalStateException("Another device is already answering this request."));

        assertEquals(new AccountNote.OpenFailed("r1", "Another device is already answering this request."),
                told.poll(5, TimeUnit.SECONDS));
    }

    @Test
    void anUncheckedApprovalIsRefusedWithWhy() {
        account.approveFails = new IllegalStateException("This join request was not checked: nothing was sent.");

        EditResult refused = asks.approve("r1");

        assertEquals("This join request was not checked: nothing was sent.", ((EditResult.Refused) refused).reason());
        account.approveFails = null;
        assertInstanceOf(EditResult.Accepted.class, asks.approve("r1"));
        assertInstanceOf(EditResult.Accepted.class, asks.refuse("r2"));
        assertInstanceOf(EditResult.Accepted.class, asks.release());
        assertEquals(List.of("approve r1", "approve r1", "refuse r2", "release"), account.asked);
    }

    @Test
    void joinRequestsFollowTheAccountAcrossRestarts() throws Exception {
        AccountAsks.Follower<?> follower = asks.follow(told::add);
        follower.check();
        account.requests.submit(new PcAccount.JoinRequest("r1", "Pixel 8"));
        assertEquals(new AccountNote.JoinAsked("r1", "Pixel 8"), told.poll(5, TimeUnit.SECONDS));

        // The pilot started again: a new account object.
        FakeAccount next = new FakeAccount();
        current.set(next);
        follower.check();
        account.requests.submit(new PcAccount.JoinRequest("r-old", "Old"));
        next.requests.submit(new PcAccount.JoinRequest("r2", "Galaxy"));

        assertEquals(new AccountNote.JoinAsked("r2", "Galaxy"), told.poll(5, TimeUnit.SECONDS));
        assertNull(told.poll(200, TimeUnit.MILLISECONDS), "the old account is no longer heard");

        follower.close();
        next.requests.submit(new PcAccount.JoinRequest("r3", "Late"));
        assertNull(told.poll(200, TimeUnit.MILLISECONDS), "closed: nothing more");
    }

    @Test
    void devicesAreToldBeforeTheAnswer() {
        List<AccountDevice> list = List.of(new AccountDevice("dev-a", "Pixel 8", "2026-12-20T09:00:00Z"));
        devices.answer = CompletableFuture.completedFuture(list);

        assertInstanceOf(EditResult.Accepted.class, asks.devices(7, "id-1", told::add));
        assertEquals(new AccountNote.Devices(7, list), told.poll());
        assertInstanceOf(EditResult.Accepted.class, asks.removeDevice(8, "id-1", "dev-b", told::add));
        assertEquals(new AccountNote.Devices(8, list), told.poll());
        assertEquals(List.of("devices id-1", "remove id-1 dev-b"), devices.asked);

        devices.answer = CompletableFuture.failedFuture(new IllegalStateException("That device is no longer on your account."));
        assertEquals("That device is no longer on your account.",
                ((EditResult.Refused) asks.removeDevice(9, "id-1", "dev-b", told::add)).reason());
        assertNull(told.poll(), "a failure tells no list");
    }

    private static final GalleryEntry SWORD = new GalleryEntry("Sword x Staff", "LiQiyeDev", "SwordXStaff", "", List.of());

    /** Account asks whose catalog lists only {@link #SWORD} as a bot. */
    private AccountAsks offering() {
        return new AccountAsks(() -> Optional.ofNullable(current.get()), devices, new BotOffers(Clock.systemUTC()),
                repo -> SWORD.answersTo(repo) ? Optional.of(SWORD) : Optional.empty());
    }

    @Test
    void aListedBotSentFromTheWebsiteIsOfferedToEveryWatcher() throws Exception {
        AccountAsks offering = offering();
        offering.followSent().check();
        offering.watchOffers(told::add);

        account.sent.submit("liqiyedev/swordxstaff");

        BotOffer offer = new BotOffer("LiQiyeDev/SwordXStaff", "Sword x Staff", "LiQiyeDev", PublisherRank.COMMUNITY);
        assertEquals(new AccountNote.BotOffered(offer), told.poll(5, TimeUnit.SECONDS), "the catalog's row, its own case");
        BlockingQueue<AccountNote> later = new LinkedBlockingQueue<>();
        offering.watchOffers(later::add);
        assertEquals(new AccountNote.BotOffered(offer), later.poll(), "a watcher that comes later hears the waiting one");

        assertInstanceOf(EditResult.Accepted.class, offering.dismissOffer("LiQiyeDev/SwordXStaff"));
        BlockingQueue<AccountNote> afterDismiss = new LinkedBlockingQueue<>();
        offering.watchOffers(afterDismiss::add);
        assertNull(afterDismiss.poll(), "dismissed: no longer waiting");
    }

    @Test
    void anUnlistedRepoSentFromTheWebsiteIsOfferedNothing() throws Exception {
        AccountAsks offering = offering();
        offering.followSent().check();
        offering.watchOffers(told::add);

        account.sent.submit("LiQiyeDev/botmaker-sdk");
        account.sent.submit("someone/unknown");

        assertNull(told.poll(500, TimeUnit.MILLISECONDS), "a plugin or an unlisted repo raises no offer");
    }

    @Test
    void sentBotsFollowTheAccountAcrossRestarts() throws Exception {
        AccountAsks offering = offering();
        offering.followSent().check();
        offering.watchOffers(told::add);
        FakeAccount next = new FakeAccount();
        current.set(next);
        offering.followSent().check();

        account.sent.submit("LiQiyeDev/SwordXStaff");
        assertNull(told.poll(300, TimeUnit.MILLISECONDS), "the old account is no longer heard");
        next.sent.submit("LiQiyeDev/SwordXStaff");
        assertInstanceOf(AccountNote.BotOffered.class, told.poll(5, TimeUnit.SECONDS));
    }
}

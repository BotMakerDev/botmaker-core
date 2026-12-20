// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.edit.EditResult;
import com.botmaker.core.pilot.account.AccountDevice;
import com.botmaker.core.pilot.account.AccountNote;
import com.botmaker.core.pilot.account.PcAccount;
import com.botmaker.core.pilot.transport.RelayTransport;
import com.botmaker.core.pilot.transport.relay.AccountLink;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * What a client asks of the BotMaker account ({@link Request.ForAccount}), answered as the pilot's asks are: an
 * {@link EditResult}, and what the asking client alone must hear (a check code, the device list, a join request) as an
 * {@link AccountNote}. The PC's own side goes through the pilot's {@link PcAccount}, which exists only while the pilot
 * is on over the relay; the device list through the relay's account socket ({@link AccountLink}), pilot on or not.
 *
 * <p>ID tokens and check codes pass through here and are never logged.
 */
final class AccountAsks {

    /** How long a claim or a device ask may take. */
    static final Duration WAIT = Duration.ofSeconds(20);
    static final String NO_RELAY = "Turn the Remote Pilot on over BotMaker's relay first: the account reaches this PC "
            + "through it.";

    /** The relay's account socket, as Studio uses it. */
    interface Devices {
        CompletableFuture<List<AccountDevice>> list(String idToken);

        CompletableFuture<List<AccountDevice>> remove(String idToken, String deviceId);

        /** The relay at {@code base}. */
        static Devices at(Supplier<URI> base) {
            return new Devices() {
                @Override
                public CompletableFuture<List<AccountDevice>> list(String idToken) {
                    return AccountLink.devices(base.get(), idToken);
                }

                @Override
                public CompletableFuture<List<AccountDevice>> remove(String idToken, String deviceId) {
                    return AccountLink.removeDevice(base.get(), idToken, deviceId);
                }
            };
        }
    }

    private final Supplier<Optional<PcAccount>> account;
    private final Devices devices;

    AccountAsks(Supplier<Optional<PcAccount>> account, Devices devices) {
        this.account = account;
        this.devices = devices;
    }

    /** Over the relay the pilot uses ({@link RelayTransport#defaultBase()}). */
    static AccountAsks of(Supplier<Optional<PcAccount>> account) {
        return new AccountAsks(account, Devices.at(RelayTransport::defaultBase));
    }

    EditResult claim(String idToken, String pcName) {
        Optional<PcAccount> on = account.get();
        if (on.isEmpty()) return new EditResult.Refused(NO_RELAY);
        try {
            PcAccount.ClaimResult result = waited(on.get().claim(idToken, pcName));
            return switch (result) {
                case CLAIMED -> accepted();
                case OWNED -> new EditResult.Refused("Another BotMaker account owns this PC: remove it from that "
                        + "account first, then sign in again here.");
                case BAD_TOKEN -> new EditResult.Refused("The relay did not accept your BotMaker sign-in: sign in again.");
                case ACCOUNTS_OFF -> new EditResult.Refused("BotMaker accounts are turned off on this relay.");
            };
        } catch (IllegalStateException failed) {
            return new EditResult.Refused(failed.getMessage());
        }
    }

    EditResult release() {
        Optional<PcAccount> on = account.get();
        if (on.isEmpty()) return new EditResult.Refused(NO_RELAY);
        on.get().release();
        return accepted();
    }

    /**
     * Opens join request {@code requestId}: answered at once, the check code told to {@code told} once the phone's
     * reveal matched its commit, or why it failed ({@link AccountNote.OpenFailed}), never a code then.
     */
    EditResult open(String requestId, Consumer<AccountNote> told) {
        Optional<PcAccount> on = account.get();
        if (on.isEmpty()) return new EditResult.Refused(NO_RELAY);
        on.get().open(requestId).whenComplete((code, failed) -> told.accept(failed == null
                ? new AccountNote.CheckCode(requestId, code)
                : new AccountNote.OpenFailed(requestId, reason(failed))));
        return accepted();
    }

    EditResult approve(String requestId) {
        Optional<PcAccount> on = account.get();
        if (on.isEmpty()) return new EditResult.Refused(NO_RELAY);
        try {
            on.get().approve(requestId);
            return accepted();
        } catch (IllegalStateException refused) {
            return new EditResult.Refused(refused.getMessage());
        }
    }

    EditResult refuse(String requestId) {
        Optional<PcAccount> on = account.get();
        if (on.isEmpty()) return new EditResult.Refused(NO_RELAY);
        on.get().refuse(requestId);
        return accepted();
    }

    /** The account's devices, told to {@code told} before the answer to the ask of id {@code asked}. */
    EditResult devices(long asked, String idToken, Consumer<AccountNote> told) {
        return listed(asked, devices.list(idToken), told);
    }

    /** Removes a device; the devices left told to {@code told} before the answer to the ask of id {@code asked}. */
    EditResult removeDevice(long asked, String idToken, String deviceId, Consumer<AccountNote> told) {
        return listed(asked, devices.remove(idToken, deviceId), told);
    }

    private EditResult listed(long id, CompletableFuture<List<AccountDevice>> asked, Consumer<AccountNote> told) {
        try {
            told.accept(new AccountNote.Devices(id, waited(asked)));
            return accepted();
        } catch (IllegalStateException failed) {
            return new EditResult.Refused(failed.getMessage());
        }
    }

    /** Hears join requests for {@code told}, following the pilot's account as it is replaced at each start. */
    Follower follow(Consumer<AccountNote> told) {
        return new Follower(told);
    }

    /**
     * Join requests of the account the pilot has now, told as {@link AccountNote.JoinAsked}. {@link #check} after each
     * change of the pilot's state: a new start brings a new account, whose requests are heard from then on, and the
     * old one's no longer.
     */
    final class Follower implements AutoCloseable {
        private final Consumer<AccountNote> told;
        // Guarded by this.
        private PcAccount heard;
        private Flow.Subscription subscription;
        private boolean closed;

        private Follower(Consumer<AccountNote> told) {
            this.told = told;
        }

        void check() {
            PcAccount now = account.get().orElse(null);
            synchronized (this) {
                if (closed || now == heard) return;
                if (subscription != null) subscription.cancel();
                subscription = null;
                heard = now;
            }
            if (now != null) now.joinRequests().subscribe(new Hearing(now));
        }

        @Override
        public void close() {
            synchronized (this) {
                closed = true;
                if (subscription != null) subscription.cancel();
                subscription = null;
                heard = null;
            }
        }

        /** One account's requests, passed on while that account is the one heard. */
        private final class Hearing implements Flow.Subscriber<PcAccount.JoinRequest> {
            private final PcAccount of;
            private Flow.Subscription mine;

            Hearing(PcAccount of) {
                this.of = of;
            }

            @Override
            public void onSubscribe(Flow.Subscription given) {
                synchronized (Follower.this) {
                    if (closed || heard != of) {
                        given.cancel();
                        return;
                    }
                    mine = given;
                    subscription = given;
                }
                given.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(PcAccount.JoinRequest request) {
                synchronized (Follower.this) {
                    if (closed || subscription != mine) return;
                }
                told.accept(new AccountNote.JoinAsked(request.requestId(), request.deviceName()));
            }

            @Override
            public void onError(Throwable failed) {
                // The account closed with the relay link; the next start brings another.
            }

            @Override
            public void onComplete() {
                // As onError.
            }
        }
    }

    private static <T> T waited(CompletableFuture<T> asked) {
        try {
            return asked.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted.");
        } catch (TimeoutException e) {
            throw new IllegalStateException("The relay did not answer in time.");
        } catch (ExecutionException e) {
            throw new IllegalStateException(reason(e.getCause()));
        }
    }

    /** A failure's sentence: the account code's messages are written for the user and name no secret. */
    private static String reason(Throwable failed) {
        Throwable cause = failed instanceof CompletionException && failed.getCause() != null ? failed.getCause() : failed;
        String message = cause == null ? null : cause.getMessage();
        return message == null || message.isBlank() ? "The relay could not do that." : message;
    }

    private static EditResult accepted() {
        return new EditResult.Accepted(List.of());
    }
}

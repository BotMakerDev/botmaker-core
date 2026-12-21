// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.botmaker.core.pilot.account.AccountDevice;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Studio's use of the relay's account socket ({@code wss://<relay>/relay/account}), one short socket per ask, signed
 * in by an ID token and registering no device: the PC is not one of the account's devices, it only lists them and
 * removes one. The first message is {@code auth{idToken}}, then {@code devices} or {@code remove-device{deviceId}}; the
 * relay answers both with {@code devices{list}}, or {@code error{of, reason}}. A refused token closes the socket 1008.
 *
 * <p>The ID token is never logged nor put in a failure's message.
 */
public final class AccountLink {

    /** How long one ask may take, sign-in included. */
    static final Duration WAIT = Duration.ofSeconds(15);
    private static final int VERSION = 1;
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final class Http {
        static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    }

    private AccountLink() {
    }

    /** The account's devices, from the relay at {@code base}. */
    public static CompletableFuture<List<AccountDevice>> devices(URI base, String idToken) {
        return ask(base, idToken, message("devices"), "devices");
    }

    /** Removes {@code deviceId} from the account; completes with the devices left. */
    public static CompletableFuture<List<AccountDevice>> removeDevice(URI base, String idToken, String deviceId) {
        ObjectNode remove = message("remove-device");
        remove.put("deviceId", deviceId);
        return ask(base, idToken, remove, "remove-device");
    }

    private static ObjectNode message(String type) {
        ObjectNode out = JSON.createObjectNode();
        out.put("type", type);
        out.put("v", VERSION);
        return out;
    }

    private static CompletableFuture<List<AccountDevice>> ask(URI base, String idToken, ObjectNode ask, String of) {
        if (idToken == null || idToken.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Sign in to BotMaker first."));
        }
        CompletableFuture<List<AccountDevice>> answer = new CompletableFuture<>();
        ObjectNode auth = message("auth");
        auth.put("idToken", idToken);
        Listener listener = new Listener(answer, of);
        CompletableFuture<WebSocket> opening = Http.CLIENT.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .buildAsync(RelayClient.socketUri(base, "/relay/account"), listener);
        opening.thenCompose(socket -> socket.sendText(auth.toString(), true))
                .thenCompose(socket -> socket.sendText(ask.toString(), true))
                .whenComplete((socket, failed) -> {
                    // A send fails too when the relay closed on a refused token: its close, read meanwhile, says why.
                    if (failed != null) CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS)
                            .execute(() -> answer.completeExceptionally(openingFailed(failed)));
                });
        answer.orTimeout(WAIT.toMillis(), TimeUnit.MILLISECONDS).whenComplete((list, failed) -> opening
                .thenAccept(socket -> socket.sendClose(WebSocket.NORMAL_CLOSURE, "").whenComplete((s, e) -> socket.abort())));
        return answer.handle((list, failed) -> {
            if (failed == null) return list;
            Throwable cause = failed instanceof java.util.concurrent.CompletionException && failed.getCause() != null
                    ? failed.getCause() : failed;
            if (cause instanceof TimeoutException) throw new IllegalStateException("The relay did not answer in time.");
            if (cause instanceof IllegalStateException said) throw said;
            throw unreachable();
        });
    }

    private static IllegalStateException unreachable() {
        return new IllegalStateException(RelayClient.UNREACHABLE);
    }

    /**
     * Why the account socket did not open. The relay answered the handshake with an HTTP status: a 404 is a relay
     * whose accounts are off (no Firebase project set, or a release before accounts), anything else a refusal; with
     * no answer at all it cannot be reached.
     */
    static IllegalStateException openingFailed(Throwable failed) {
        for (Throwable t = failed; t != null; t = t.getCause()) {
            if (t instanceof WebSocketHandshakeException refused) {
                int status = refused.getResponse().statusCode();
                return new IllegalStateException(switch (status) {
                    case 404 -> "The BotMaker relay has accounts turned off: QR pairing still works.";
                    case 429 -> "The relay is busy: try again in a moment.";
                    default -> "The BotMaker relay refused the account link (HTTP " + status + ").";
                });
            }
        }
        return unreachable();
    }

    /** Reads the relay's answers; the first {@code devices}, or an {@code error} of the ask, ends it. */
    private static final class Listener implements WebSocket.Listener {
        private final CompletableFuture<List<AccountDevice>> answer;
        private final String of;
        private final StringBuilder text = new StringBuilder();

        Listener(CompletableFuture<List<AccountDevice>> answer, String of) {
            this.answer = answer;
            this.of = of;
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence part, boolean last) {
            text.append(part);
            if (last) {
                String whole = text.toString();
                text.setLength(0);
                read(whole);
            }
            socket.request(1);
            return null;
        }

        private void read(String whole) {
            JsonNode m;
            try {
                m = JSON.readTree(whole);
            } catch (Exception e) {
                return;
            }
            switch (m.path("type").asText("")) {
                case "devices" -> {
                    List<AccountDevice> list = new ArrayList<>();
                    for (JsonNode d : m.path("list")) {
                        String id = d.path("deviceId").asText("");
                        if (!id.isBlank()) {
                            list.add(new AccountDevice(id, d.path("name").asText(""), d.path("lastSeen").asText("")));
                        }
                    }
                    answer.complete(List.copyOf(list));
                }
                case "error" -> {
                    String reason = m.path("reason").asText("");
                    if (!of.equals(m.path("of").asText()) && !"message".equals(m.path("of").asText())) return;
                    answer.completeExceptionally(new IllegalStateException(switch (reason) {
                        case "unknown-device" -> "That device is no longer on your account.";
                        case "busy" -> "The relay is busy: try again in a moment.";
                        default -> "The relay refused that (" + (reason.matches("[a-z-]{1,40}") ? reason : "?") + ").";
                    }));
                }
                default -> { /* another message of the account socket: not this ask's */ }
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
            answer.completeExceptionally(new IllegalStateException(status == 1008
                    ? "The relay did not accept your BotMaker sign-in: sign in again."
                    : "The relay closed the account link."));
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            answer.completeExceptionally(unreachable());
        }
    }
}

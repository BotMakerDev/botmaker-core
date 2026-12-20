// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.sharing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Firebase session over a stubbed HTTP: what it posts, what it keeps, when it refreshes. */
class FirebaseSessionTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEY = "test-api-key";

    /** One request the session made. */
    private record Sent(URI uri, String contentType, String body) {
    }

    /** Answers each post with the next queued body (status 200), recording what was posted. */
    private static final class StubHttp implements FirebaseSession.Http {
        final List<Sent> sent = new ArrayList<>();
        final Deque<FirebaseSession.Http.Response> answers = new ArrayDeque<>();
        /** When set, the next post answers with it, completed by the test later; then it is cleared. */
        CompletableFuture<Response> blocked;

        void answer(String body) {
            answers.add(new FirebaseSession.Http.Response(200, body));
        }

        @Override
        public CompletableFuture<Response> post(URI uri, String contentType, String body) {
            sent.add(new Sent(uri, contentType, body));
            if (blocked != null) {
                CompletableFuture<Response> held = blocked;
                blocked = null;
                return held;
            }
            Response next = answers.poll();
            return next == null ? CompletableFuture.failedFuture(new IllegalStateException("no answer queued"))
                    : CompletableFuture.completedFuture(next);
        }
    }

    /** A credentials file in memory. */
    private static final class MapStore implements FirebaseSession.Store {
        final Map<String, String> held = new HashMap<>();

        @Override
        public String read(String key) {
            return held.getOrDefault(key, "");
        }

        @Override
        public void store(String key, String value) {
            held.put(key, value);
        }

        @Override
        public void remove(String key) {
            held.remove(key);
        }
    }

    /** A clock the test moves. */
    private static final class StepClock extends Clock {
        Instant now = Instant.parse("2026-12-20T10:00:00Z");

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final StubHttp http = new StubHttp();
    private final MapStore store = new MapStore();
    private final StepClock clock = new StepClock();
    private final FirebaseSession session = new FirebaseSession(KEY, http, store, clock);

    private static String signedIn(String idToken, String refresh) {
        return "{\"idToken\":\"" + idToken + "\",\"refreshToken\":\"" + refresh
                + "\",\"expiresIn\":\"3600\",\"localId\":\"uid-1\",\"email\":\"me@example.com\"}";
    }

    private static Map<String, String> form(String body) {
        Map<String, String> out = new HashMap<>();
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    @Test
    void googleIdTokenExchanged() throws Exception {
        http.answer(signedIn("fb-id-1", "fb-refresh-1"));

        assertEquals("fb-id-1", session.signInWithGoogle("google-id-token").get());

        Sent sent = http.sent.getFirst();
        assertEquals(URI.create("https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=" + KEY), sent.uri());
        assertEquals("application/json", sent.contentType());
        JsonNode body = JSON.readTree(sent.body());
        assertEquals("id_token=google-id-token&providerId=google.com", body.path("postBody").asText());
        assertEquals("http://localhost", body.path("requestUri").asText());
        assertTrue(body.path("returnSecureToken").asBoolean());
        assertEquals("fb-refresh-1", store.read(FirebaseSession.REFRESH_KEY));
        assertTrue(session.isSignedIn());
        assertEquals("fb-id-1", session.idToken().get(), "a fresh token is used as it is");
        assertEquals(1, http.sent.size());
    }

    @Test
    void githubTokenExchanged() throws Exception {
        http.answer(signedIn("fb-id-2", "fb-refresh-2"));

        assertEquals("fb-id-2", session.signInWithGitHub("gho_account").get());

        JsonNode body = JSON.readTree(http.sent.getFirst().body());
        assertEquals("access_token=gho_account&providerId=github.com", body.path("postBody").asText());
        assertEquals("http://localhost", body.path("requestUri").asText());
        assertEquals("fb-refresh-2", store.read(FirebaseSession.REFRESH_KEY));
        assertEquals("gho_account", store.read(FirebaseSession.GITHUB_KEY));
    }

    @Test
    void idTokenRefreshedWhenWithinFiveMinutesOfExpiry() throws Exception {
        http.answer(signedIn("fb-id-1", "fb-refresh-1"));
        session.signInWithGoogle("google-id-token").get();

        clock.now = clock.now.plus(Duration.ofMinutes(54));
        assertEquals("fb-id-1", session.idToken().get(), "six minutes left: still good");
        assertEquals(1, http.sent.size());

        clock.now = clock.now.plus(Duration.ofMinutes(2));
        http.answer("{\"id_token\":\"fb-id-new\",\"refresh_token\":\"fb-refresh-new\",\"expires_in\":\"3600\"}");
        assertEquals("fb-id-new", session.idToken().get());

        Sent refresh = http.sent.get(1);
        assertEquals(URI.create("https://securetoken.googleapis.com/v1/token?key=" + KEY), refresh.uri());
        assertEquals("application/x-www-form-urlencoded", refresh.contentType());
        assertEquals(Map.of("grant_type", "refresh_token", "refresh_token", "fb-refresh-1"), form(refresh.body()));
        assertEquals("fb-refresh-new", store.read(FirebaseSession.REFRESH_KEY));
    }

    @Test
    void storedRefreshTokenSignsInAfterARestart() throws Exception {
        store.store(FirebaseSession.REFRESH_KEY, "kept-refresh");
        FirebaseSession later = new FirebaseSession(KEY, http, store, clock);
        assertTrue(later.isSignedIn());
        http.answer("{\"id_token\":\"fb-id-3\",\"refresh_token\":\"kept-refresh\",\"expires_in\":\"3600\"}");

        assertEquals("fb-id-3", later.idToken().get());
    }

    @Test
    void signOutForgetsRefreshToken() throws Exception {
        http.answer(signedIn("fb-id-2", "fb-refresh-2"));
        session.signInWithGitHub("gho_account").get();

        session.signOut();

        assertFalse(session.isSignedIn());
        assertEquals("", store.read(FirebaseSession.REFRESH_KEY));
        assertEquals("", store.read(FirebaseSession.GITHUB_KEY));
        ExecutionException e = assertThrows(ExecutionException.class, () -> session.idToken().get());
        assertTrue(e.getCause() instanceof IllegalStateException);
        assertEquals(1, http.sent.size(), "signed out: nothing is asked of Firebase");
    }

    @Test
    void publishingGitHubTokenUntouched() throws Exception {
        store.store("github_token", "gho_publishing");
        store.store("github_login", "me");
        http.answer(signedIn("fb-id-2", "fb-refresh-2"));

        session.signInWithGitHub("gho_account").get();
        assertEquals("gho_publishing", store.read("github_token"));
        session.signOut();

        assertEquals("gho_publishing", store.read("github_token"));
        assertEquals("me", store.read("github_login"));
        assertFalse(FirebaseSession.GITHUB_KEY.equals("github_token"));
    }

    @Test
    void refusedRefreshSignsOutWithoutSayingTheToken() throws Exception {
        store.store(FirebaseSession.REFRESH_KEY, "revoked-refresh");
        FirebaseSession later = new FirebaseSession(KEY, http, store, clock);
        http.answers.add(new FirebaseSession.Http.Response(400,
                "{\"error\":{\"code\":400,\"message\":\"TOKEN_EXPIRED\"}}"));

        ExecutionException e = assertThrows(ExecutionException.class, () -> later.idToken().get());

        assertFalse(e.getCause().getMessage().contains("revoked-refresh"));
        assertFalse(later.isSignedIn());
        assertEquals("", store.read(FirebaseSession.REFRESH_KEY));
    }

    @Test
    void refusedSignInNamesFirebasesCodeButNotItsFreeText() throws Exception {
        http.answers.add(new FirebaseSession.Http.Response(400, "{\"error\":{\"code\":400,\"message\":"
                + "\"INVALID_IDP_RESPONSE : Unsuccessful check authorization response from Github: {not found}\"}}"));

        ExecutionException e = assertThrows(ExecutionException.class, () -> session.signInWithGitHub("gho_x").get());

        assertEquals("Firebase refused the sign-in: INVALID_IDP_RESPONSE.", e.getCause().getMessage());
    }

    @Test
    void signOutDuringRefreshStoresNothing() throws Exception {
        store.store(FirebaseSession.REFRESH_KEY, "kept-refresh");
        FirebaseSession later = new FirebaseSession(KEY, http, store, clock);
        CompletableFuture<FirebaseSession.Http.Response> held = new CompletableFuture<>();
        http.blocked = held;

        CompletableFuture<String> refreshing = later.idToken();
        later.signOut();
        held.complete(new FirebaseSession.Http.Response(200,
                "{\"id_token\":\"late-id\",\"refresh_token\":\"late-refresh\",\"expires_in\":\"3600\"}"));

        assertThrows(Exception.class, () -> refreshing.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("", store.read(FirebaseSession.REFRESH_KEY));
        assertFalse(later.isSignedIn());
        ExecutionException again = assertThrows(ExecutionException.class, () -> later.idToken().get());
        assertTrue(again.getCause() instanceof IllegalStateException);
    }

    @Test
    void signOutDuringGitHubSignInStoresNothing() throws Exception {
        CompletableFuture<FirebaseSession.Http.Response> held = new CompletableFuture<>();
        http.blocked = held;

        CompletableFuture<String> signingIn = session.signInWithGitHub("gho_account");
        session.signOut();
        held.complete(new FirebaseSession.Http.Response(200, signedIn("fb-id-2", "fb-refresh-2")));

        assertThrows(Exception.class, () -> signingIn.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("", store.read(FirebaseSession.REFRESH_KEY));
        assertEquals("", store.read(FirebaseSession.GITHUB_KEY));
        assertEquals("", store.read("firebase_email"));
    }

    @Test
    void needConfirmationGivesClearMessage() {
        http.answer("{\"federatedId\":\"https://github.com/1\",\"providerId\":\"github.com\",\"email\":\"me@example.com\","
                + "\"needConfirmation\":true,\"verifiedProvider\":[\"google.com\"]}");

        ExecutionException e = assertThrows(ExecutionException.class, () -> session.signInWithGitHub("gho_account").get());

        assertEquals("This email already has a BotMaker account through another sign-in (for example Google). "
                + "Sign in with that one.", e.getCause().getMessage());
        assertFalse(session.isSignedIn());
        assertEquals("", store.read(FirebaseSession.GITHUB_KEY));
    }

    @Test
    void rateLimitedRefreshKeepsSession() {
        store.store(FirebaseSession.REFRESH_KEY, "kept-refresh");
        FirebaseSession later = new FirebaseSession(KEY, http, store, clock);
        http.answers.add(new FirebaseSession.Http.Response(429,
                "{\"error\":{\"code\":429,\"message\":\"TOO_MANY_ATTEMPTS_TRY_LATER\"}}"));
        http.answers.add(new FirebaseSession.Http.Response(503, "{}"));

        assertThrows(ExecutionException.class, () -> later.idToken().get());
        assertThrows(ExecutionException.class, () -> later.idToken().get());

        assertTrue(later.isSignedIn());
        assertEquals("kept-refresh", store.read(FirebaseSession.REFRESH_KEY));
    }

    @Test
    void apiKeyComesFromConfiguration() {
        assertEquals("", FirebaseSession.apiKey(Map.of(), Map.of()));
        assertEquals("from-env", FirebaseSession.apiKey(Map.of(), Map.of(FirebaseSession.API_KEY_ENV, "from-env")));
        assertEquals("from-prop", FirebaseSession.apiKey(Map.of(FirebaseSession.API_KEY_PROPERTY, " from-prop "),
                Map.of(FirebaseSession.API_KEY_ENV, "from-env")));
    }
}

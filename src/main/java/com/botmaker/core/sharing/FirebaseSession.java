// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.sharing;

import com.botmaker.shared.github.GitHubConfig;
import com.botmaker.shared.oauth.Credentials;
import com.botmaker.shared.oauth.DeviceFlow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * The BotMaker account on this PC: a Firebase session (project {@code botmaker-pilot}) made from a Google or GitHub
 * sign-in through the Identity Toolkit REST call {@code accounts:signInWithIdp}, then kept alive with its refresh token
 * ({@code securetoken} {@code grant_type=refresh_token}). The ID token it hands out is what the relay verifies.
 *
 * <p>The refresh token sits in {@link Credentials} under {@value #REFRESH_KEY}; the GitHub token of the account's own
 * sign-in under {@value #GITHUB_KEY}, apart from the publishing sign-in's {@code github_token}, which this never reads
 * or changes: signing in to one does not sign in to the other.
 *
 * <p>The Firebase web API key is configuration, read at runtime: the system property {@value #API_KEY_PROPERTY}, else
 * the environment variable {@value #API_KEY_ENV}. With neither, {@link #configured()} is empty and nothing is shown.
 *
 * <p>No token is ever logged or put in an exception's message.
 */
public final class FirebaseSession {

    /** Where the Firebase refresh token is kept in {@link Credentials}. */
    public static final String REFRESH_KEY = "firebase_refresh";
    /** Where the BotMaker account's own GitHub token is kept, apart from the publishing {@code github_token}. */
    public static final String GITHUB_KEY = "botmaker_account_github_token";
    /** The signed-in email, shown in the account bar; not a secret. */
    static final String EMAIL_KEY = "firebase_email";
    /** The system property holding the Firebase web API key. */
    public static final String API_KEY_PROPERTY = "botmaker.firebase.apiKey";
    /** The environment variable holding it when the property is not set. */
    public static final String API_KEY_ENV = "BOTMAKER_FIREBASE_API_KEY";
    /** The system property naming the GitHub OAuth app of the account sign-in; the publishing app when unset. */
    public static final String GITHUB_CLIENT_PROPERTY = "botmaker.account.githubClientId";

    static final String SIGN_IN_URL = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=";
    static final String REFRESH_URL = "https://securetoken.googleapis.com/v1/token?key=";
    /** An ID token this close to its expiry is refreshed before it is handed out. */
    static final Duration EARLY = Duration.ofMinutes(5);

    private static final ObjectMapper JSON = new ObjectMapper();
    /** The securetoken error codes of a refresh token that will never work again. */
    static final Set<String> DEAD_TOKEN = Set.of("INVALID_REFRESH_TOKEN", "TOKEN_EXPIRED", "USER_DISABLED",
            "USER_NOT_FOUND");

    /** One HTTP post; a test stubs it. */
    @FunctionalInterface
    public interface Http {
        /** An answer: its status and body. */
        record Response(int status, String body) {
        }

        CompletableFuture<Response> post(URI uri, String contentType, String body);

        /** The JDK client. */
        static Http jdk() {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
            return (uri, contentType, body) -> client.sendAsync(HttpRequest.newBuilder(uri)
                            .timeout(Duration.ofSeconds(20))
                            .header("Content-Type", contentType)
                            .header("Accept", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(), HttpResponse.BodyHandlers.ofString())
                    .thenApply(r -> new Response(r.statusCode(), r.body()));
        }
    }

    /** Where the tokens are kept; {@link Credentials} outside tests. */
    public interface Store {
        String read(String key);

        void store(String key, String value);

        void remove(String key);

        static Store credentials() {
            return new Store() {
                @Override
                public String read(String key) {
                    return Credentials.read(key);
                }

                @Override
                public void store(String key, String value) {
                    Credentials.store(key, value);
                }

                @Override
                public void remove(String key) {
                    Credentials.remove(key);
                }
            };
        }
    }

    private final String apiKey;
    private final Http http;
    private final Store store;
    private final Clock clock;

    // Guarded by this.
    private String idToken;
    private Instant expires = Instant.EPOCH;
    private CompletableFuture<String> refreshing;
    /** Sign-ins under way, failed by a sign-out. */
    private final List<CompletableFuture<String>> inFlight = new ArrayList<>();
    /** Moves on at each sign-out: a refresh or sign-in started before it stores nothing. */
    private long generation;

    public FirebaseSession(String apiKey, Http http, Store store, Clock clock) {
        if (apiKey == null || apiKey.isBlank()) throw new IllegalArgumentException("a Firebase session needs an API key");
        this.apiKey = apiKey.strip();
        this.http = http;
        this.store = store;
        this.clock = clock;
    }

    /** The session of this PC when a Firebase API key is configured; empty otherwise. */
    public static Optional<FirebaseSession> configured() {
        Map<String, String> properties = new java.util.HashMap<>();
        String set = System.getProperty(API_KEY_PROPERTY);
        if (set != null) properties.put(API_KEY_PROPERTY, set);
        String key = apiKey(properties, System.getenv());
        return key.isEmpty() ? Optional.empty()
                : Optional.of(new FirebaseSession(key, Http.jdk(), Store.credentials(), Clock.systemUTC()));
    }

    /** The API key {@code properties} or else {@code env} hold; {@code ""} when neither does. */
    static String apiKey(Map<String, String> properties, Map<String, String> env) {
        String set = properties.get(API_KEY_PROPERTY);
        if (set != null && !set.isBlank()) return set.strip();
        String from = env.get(API_KEY_ENV);
        return from == null ? "" : from.strip();
    }

    /**
     * The device flow of the account's GitHub sign-in: the OAuth app {@value #GITHUB_CLIENT_PROPERTY} names (the one
     * whose client id and secret are entered in the Firebase console), else the publishing app's; read-only scopes.
     */
    public static DeviceFlow gitHubFlow() {
        String set = System.getProperty(GITHUB_CLIENT_PROPERTY);
        String client = set == null || set.isBlank() ? GitHubConfig.OAUTH_CLIENT_ID : set.strip();
        return new DeviceFlow("GitHub", GitHubConfig.DEVICE_CODE_URL, GitHubConfig.ACCESS_TOKEN_URL,
                Map.of("client_id", client, "scope", "read:user user:email"), Map.of("client_id", client), 900);
    }

    /** Whether a refresh token is kept: the account is signed in on this PC. */
    public boolean isSignedIn() {
        return !store.read(REFRESH_KEY).isBlank();
    }

    /** The signed-in email when Firebase gave one; {@code ""} otherwise. */
    public String email() {
        return store.read(EMAIL_KEY);
    }

    /** Exchanges a Google ID token for a Firebase session; completes with the Firebase ID token. */
    public CompletableFuture<String> signInWithGoogle(String googleIdToken) {
        return signIn("id_token=" + encode(googleIdToken) + "&providerId=google.com", null);
    }

    /**
     * Exchanges a GitHub access token of the account's own sign-in for a Firebase session, keeping that token under
     * {@value #GITHUB_KEY}; completes with the Firebase ID token.
     */
    public CompletableFuture<String> signInWithGitHub(String githubAccessToken) {
        return signIn("access_token=" + encode(githubAccessToken) + "&providerId=github.com", githubAccessToken);
    }

    /** A Firebase ID token with more than five minutes left, refreshed first when needed; fails when signed out. */
    public CompletableFuture<String> idToken() {
        synchronized (this) {
            if (idToken != null && clock.instant().plus(EARLY).isBefore(expires)) {
                return CompletableFuture.completedFuture(idToken);
            }
            if (refreshing != null) return refreshing;
            String refresh = store.read(REFRESH_KEY);
            if (refresh.isBlank()) {
                return CompletableFuture.failedFuture(new IllegalStateException("Not signed in to BotMaker."));
            }
            long started = generation;
            String form = "grant_type=refresh_token&refresh_token=" + encode(refresh);
            CompletableFuture<String> next = http.post(URI.create(REFRESH_URL + apiKey),
                            "application/x-www-form-urlencoded", form)
                    .thenApply(response -> {
                        JsonNode body = answer(response, true, started);
                        return held(started, body.path("id_token").asText(""), body.path("refresh_token").asText(""),
                                body.path("expires_in").asText(""), null, null);
                    });
            refreshing = next;
            next.whenComplete((id, failed) -> {
                synchronized (this) {
                    if (refreshing == next) refreshing = null;
                }
            });
            return next;
        }
    }

    /**
     * Forgets the session: the refresh token, the ID token and the account's GitHub token. A refresh or sign-in still
     * under way when it runs is failed, and what it brings back later is dropped, never stored.
     */
    public void signOut() {
        List<CompletableFuture<String>> cut;
        synchronized (this) {
            generation++;
            idToken = null;
            expires = Instant.EPOCH;
            cut = new ArrayList<>(inFlight);
            if (refreshing != null) cut.add(refreshing);
            inFlight.clear();
            refreshing = null;
            store.remove(REFRESH_KEY);
            store.remove(GITHUB_KEY);
            store.remove(EMAIL_KEY);
        }
        IllegalStateException out = new IllegalStateException("Signed out of BotMaker.");
        cut.forEach(f -> f.completeExceptionally(out));
    }

    private CompletableFuture<String> signIn(String postBody, String githubToken) {
        ObjectNode request = JSON.createObjectNode();
        request.put("postBody", postBody);
        request.put("requestUri", "http://localhost");
        request.put("returnSecureToken", true);
        request.put("returnIdpCredential", true);
        CompletableFuture<String> next;
        synchronized (this) {
            long started = generation;
            next = http.post(URI.create(SIGN_IN_URL + apiKey), "application/json", request.toString())
                    .thenApply(response -> {
                        JsonNode body = answer(response, false, started);
                        if (body.path("needConfirmation").asBoolean(false)) {
                            throw new IllegalStateException("This email already has a BotMaker account through another "
                                    + "sign-in (for example Google). Sign in with that one.");
                        }
                        return held(started, body.path("idToken").asText(""), body.path("refreshToken").asText(""),
                                body.path("expiresIn").asText(""), body.path("email").asText(""), githubToken);
                    });
            inFlight.add(next);
        }
        next.whenComplete((id, failed) -> {
            synchronized (this) {
                inFlight.remove(next);
            }
        });
        return next;
    }

    /**
     * Keeps a new session (ID token, refresh token, and for a sign-in its email and the account's GitHub token) when no
     * sign-out ran since generation {@code started}; completes with the ID token. After a sign-out it stores nothing.
     *
     * @param email       {@code null} for a refresh, which leaves the email as it is
     * @param githubToken the account's GitHub token to keep, or {@code null}
     */
    private String held(long started, String id, String refresh, String expiresIn, String email, String githubToken) {
        if (id.isBlank() || refresh.isBlank()) throw new IllegalStateException("Firebase gave no session.");
        long seconds;
        try {
            seconds = Long.parseLong(expiresIn.strip());
        } catch (NumberFormatException e) {
            seconds = 3600;
        }
        synchronized (this) {
            if (generation != started) throw new IllegalStateException("Signed out of BotMaker.");
            store.store(REFRESH_KEY, refresh);
            if (email != null) {
                if (email.isBlank()) store.remove(EMAIL_KEY);
                else store.store(EMAIL_KEY, email);
            }
            if (githubToken != null) store.store(GITHUB_KEY, githubToken);
            idToken = id;
            expires = clock.instant().plusSeconds(seconds);
        }
        return id;
    }

    /**
     * The body of a 200 answer. Any other is failed with Firebase's error code only (it names no token). A refresh
     * refused because the token is dead (HTTP 400 with {@link #DEAD_TOKEN} codes, or 401/403) forgets the session, as
     * the account then has to sign in again; any other failure (429, 5xx) keeps it for a later try.
     */
    private JsonNode answer(Http.Response response, boolean refresh, long started) {
        JsonNode body;
        try {
            body = JSON.readTree(response.body() == null ? "" : response.body());
        } catch (Exception e) {
            body = null;
        }
        if (response.status() == 200 && body != null && body.isObject()) return body;
        if (response.status() == 200) {
            throw new CompletionException(new IllegalStateException("Firebase's answer could not be read."));
        }
        String code = body == null ? "" : body.path("error").path("message").asText("");
        // Firebase appends free text after the code ("INVALID_IDP_RESPONSE : ..."): keep the code, never the text.
        int space = code.indexOf(' ');
        if (space > 0) code = code.substring(0, space);
        if (!code.matches("[A-Z_a-z0-9]{0,80}")) code = "";
        String bare = code;
        boolean dead = response.status() == 401 || response.status() == 403
                || (response.status() == 400 && DEAD_TOKEN.contains(bare.strip()));
        if (refresh && dead) {
            synchronized (this) {
                if (generation == started) signOut();
            }
        }
        throw new CompletionException(new IllegalStateException(code.isBlank()
                ? "Firebase refused the sign-in (HTTP " + response.status() + ")."
                : "Firebase refused the sign-in: " + code + "."));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}

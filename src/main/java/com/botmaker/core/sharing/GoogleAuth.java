// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.sharing;

import com.botmaker.shared.github.GitHubAuth;
import com.botmaker.shared.oauth.Credentials;
import com.botmaker.shared.oauth.DeviceCode;
import com.botmaker.shared.oauth.DeviceFlow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * "Sign in with Google" via the OAuth 2.0 <b>device flow</b> ({@link DeviceFlow}) — the user authorizes in their
 * browser and never pastes a token. The twin of {@link GitHubAuth}: both run the same flow and persist to the
 * same {@link Credentials} file, under distinct keys.
 *
 * <p><b>No backend yet.</b> This is the sign-in plumbing plus a signed-in identity (the user's email); nothing
 * is gated on it. It stays inert until {@link GoogleConfig#OAUTH_CLIENT_ID} is set, at which point
 * {@link #isConfigured()} turns true and the UI offers the button.
 */
public final class GoogleAuth {

    private static final String TOKEN_KEY = "google_token";

    private static final DeviceFlow FLOW = new DeviceFlow("Google",
            GoogleConfig.DEVICE_CODE_URL, GoogleConfig.ACCESS_TOKEN_URL,
            Map.of("client_id", GoogleConfig.OAUTH_CLIENT_ID, "scope", GoogleConfig.SCOPE),
            clientParams(),
            1800);

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    private volatile String token;
    private volatile String email;
    private volatile String idToken;

    public GoogleAuth() {
        String stored = Credentials.read(TOKEN_KEY);
        this.token = stored.isBlank() ? null : stored;
    }

    public boolean isConfigured() {
        return GoogleConfig.isConfigured();
    }

    public boolean isAuthenticated() {
        return token != null && !token.isBlank();
    }

    public String token() {
        return token;
    }

    /**
     * The signed-in user's email, resolved lazily from Google's userinfo endpoint and cached for the session.
     * Resolves to {@code ""} when not signed in or unreachable. Runs the call off the FX thread.
     */
    public CompletableFuture<String> email() {
        if (!isAuthenticated()) return CompletableFuture.completedFuture("");
        String cached = email;
        if (cached != null) return CompletableFuture.completedFuture(cached);
        HttpRequest req = HttpRequest.newBuilder(URI.create(GoogleConfig.USERINFO_URL))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .GET()
                .build();
        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).thenApply(resp -> {
            try {
                JsonNode n = mapper.readTree(resp.body());
                String e = n.path("email").asText("");
                if (!e.isBlank()) email = e;
                return e;
            } catch (Exception ex) {
                return "";
            }
        });
    }

    public void signOut() {
        token = null;
        email = null;
        idToken = null;
        Credentials.remove(TOKEN_KEY);
    }

    /** Step 1: request a device + user code from Google. */
    public CompletableFuture<DeviceCode> requestDeviceCode() {
        return FLOW.requestCode();
    }

    /**
     * Step 2: poll Google until the user authorizes (or the code expires / is denied). On success the token is
     * stored and returned. Runs on a background thread — do not call on the FX thread.
     */
    public CompletableFuture<String> pollForToken(DeviceCode code) {
        return pollForToken(code, () -> false);
    }

    /**
     * {@link #pollForToken(DeviceCode)}, stopping when {@code cancelled} says so. Polls on its own rather than through
     * {@link DeviceFlow#pollForToken}, which returns the access token alone: the {@code id_token} that the
     * {@code openid} scope adds is kept too ({@link #idToken()}), as the BotMaker account's Firebase sign-in takes it.
     */
    public CompletableFuture<String> pollForToken(DeviceCode code, BooleanSupplier cancelled) {
        return CompletableFuture.supplyAsync(() -> {
            long deadline = System.currentTimeMillis() + code.expiresInSeconds() * 1000L;
            int interval = Math.max(1, code.intervalSeconds());
            while (System.currentTimeMillis() < deadline) {
                pause(interval);
                if (cancelled.getAsBoolean()) throw new CancellationException("Sign-in was cancelled.");
                JsonNode n = pollOnce(code.deviceCode());
                if (n == null) continue;
                if (n.hasNonNull("access_token")) {
                    String t = n.get("access_token").asText();
                    Credentials.store(TOKEN_KEY, t);
                    this.token = t;
                    this.idToken = n.path("id_token").asText("").isBlank() ? null : n.get("id_token").asText();
                    this.email = null; // re-resolve for the (possibly new) account
                    return t;
                }
                switch (n.path("error").asText("")) {
                    case "", "authorization_pending" -> { /* keep waiting */ }
                    case "slow_down" -> interval += 5;
                    case "access_denied" -> throw new RuntimeException("Authorization was denied.");
                    case "expired_token" -> throw new RuntimeException("The code expired. Please try again.");
                    default -> throw new RuntimeException("Google sign-in failed: " + n.path("error").asText());
                }
            }
            throw new RuntimeException("Sign-in timed out. Please try again.");
        });
    }

    /**
     * The Google ID token of the last sign-in in this session (it lives an hour and is not stored), or {@code null}:
     * what the BotMaker account exchanges for its Firebase session. Never logged.
     */
    public String idToken() {
        return idToken;
    }

    private JsonNode pollOnce(String deviceCode) {
        Map<String, String> params = new LinkedHashMap<>(clientParams());
        params.put("device_code", deviceCode);
        params.put("grant_type", "urn:ietf:params:oauth:grant-type:device_code");
        StringBuilder form = new StringBuilder();
        params.forEach((k, v) -> {
            if (!form.isEmpty()) form.append('&');
            form.append(URLEncoder.encode(k, StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(v, StandardCharsets.UTF_8));
        });
        HttpRequest req = HttpRequest.newBuilder(URI.create(GoogleConfig.ACCESS_TOKEN_URL))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form.toString()))
                .build();
        try {
            return mapper.readTree(http.send(req, HttpResponse.BodyHandlers.ofString()).body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null; // transient; keep polling
        }
    }

    private static void pause(int seconds) {
        try {
            Thread.sleep(seconds * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** What every poll sends besides the device code: the client, and its secret when Google issued one. */
    private static Map<String, String> clientParams() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", GoogleConfig.OAUTH_CLIENT_ID);
        if (!GoogleConfig.OAUTH_CLIENT_SECRET.isBlank()) {
            params.put("client_secret", GoogleConfig.OAUTH_CLIENT_SECRET);
        }
        return params;
    }
}

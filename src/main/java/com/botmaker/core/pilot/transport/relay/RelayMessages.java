// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Base64;

/**
 * The relay's text messages that the PC sends or reads: JSON with {@code "type"} and {@code "v":1}, then its fields,
 * as the relay's {@code RelayMessage} and its {@code relay-messages-golden.json} pin them. Core keeps this small copy
 * so it depends on nothing of the relay.
 */
final class RelayMessages {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int SALT_BYTES = 16;

    private RelayMessages() {
    }

    /** The {@code type} of a version-1 message, or {@code ""} for anything else. */
    static String type(String text) {
        JsonNode node = read(text);
        return node == null ? "" : node.get("type").textValue();
    }

    /** The non-empty string {@code name} of a version-1 message, or null. */
    static String field(String text, String name) {
        JsonNode node = read(text);
        JsonNode value = node == null ? null : node.get(name);
        return value != null && value.isTextual() && !value.textValue().isEmpty() ? value.textValue() : null;
    }

    /** The salt of a {@code hello}: 16 bytes sent as base64url without padding; null for anything else. */
    static byte[] helloSalt(String text) {
        if (!"hello".equals(type(text))) return null;
        String salt = field(text, "salt");
        if (salt == null || salt.length() != 22 || salt.contains("=")) return null;
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(salt);
            return bytes.length == SALT_BYTES ? bytes : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String hello(byte[] salt) {
        return write("hello", "salt", Base64.getUrlEncoder().withoutPadding().encodeToString(salt));
    }

    static String paired(String connId) {
        return write("paired", "connId", connId);
    }

    static String refused(String connId) {
        return write("refused", "connId", connId);
    }

    static String forgetPush() {
        return write("forget-push", null, null);
    }

    /** {@code {"type":"wake","v":1}}: the relay pushes the PC's registered phones, once a minute at most. */
    static String wake() {
        return write("wake", null, null);
    }

    // ---- accounts (PC control socket) ----

    /** {@code claim{idToken,name}}: this PC for the account of the ID token, under its display name. */
    static String claim(String idToken, String name) {
        ObjectNode out = start("claim");
        out.put("idToken", idToken);
        out.put("name", name);
        return out.toString();
    }

    static String release() {
        return write("release", null, null);
    }

    /** {@code join-open{requestId,nonce}}: this PC opens a join request with its 32-byte nonce. */
    static String joinOpen(String requestId, byte[] nonce) {
        ObjectNode out = start("join-open");
        out.put("requestId", requestId);
        out.put("nonce", base64(nonce));
        return out.toString();
    }

    /** {@code approve{requestId,sealed}}: the pairing sealed to the joiner's key. */
    static String approve(String requestId, byte[] sealed) {
        ObjectNode out = start("approve");
        out.put("requestId", requestId);
        out.put("sealed", base64(sealed));
        return out.toString();
    }

    static String refuse(String requestId) {
        return write("refuse", "requestId", requestId);
    }

    /** {@code device-approved{deviceId,idToken}}: a QR-paired phone of the owner proved itself over the pipe. */
    static String deviceApproved(String deviceId, String idToken) {
        ObjectNode out = start("device-approved");
        out.put("deviceId", deviceId);
        out.put("idToken", idToken);
        return out.toString();
    }

    /** {@code rekeyed{sealed:[{deviceId,blob}]}}: the new pairing sealed to each device, in the given order. */
    static String rekeyed(java.util.List<java.util.Map.Entry<String, byte[]>> sealed) {
        ObjectNode out = start("rekeyed");
        var array = out.putArray("sealed");
        for (var entry : sealed) array.addObject().put("deviceId", entry.getKey()).put("blob", base64(entry.getValue()));
        return out.toString();
    }

    /** A version-1 message as JSON, or null. */
    static JsonNode node(String text) {
        return read(text);
    }

    /** The bytes of base64url (no padding) field {@code name} of {@code node} when they are exactly {@code n}; else null. */
    static byte[] bytes(JsonNode node, String name, int n) {
        JsonNode value = node == null ? null : node.get(name);
        if (value == null || !value.isTextual() || value.textValue().contains("=")) return null;
        try {
            byte[] out = Base64.getUrlDecoder().decode(value.textValue());
            return out.length == n ? out : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Whether {@code id} is a relay id: 26 characters of lowercase base32. */
    static boolean isId(String id) {
        return id != null && id.length() == 26 && id.chars().allMatch(c -> c >= 'a' && c <= 'z' || c >= '2' && c <= '7');
    }

    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static ObjectNode start(String type) {
        ObjectNode out = JSON.createObjectNode();
        out.put("type", type);
        out.put("v", 1);
        return out;
    }

    private static JsonNode read(String text) {
        if (text == null) return null;
        try {
            JsonNode node = JSON.readTree(text);
            if (node == null || !node.isObject()) return null;
            JsonNode v = node.get("v");
            JsonNode type = node.get("type");
            if (v == null || !v.isIntegralNumber() || !v.canConvertToInt() || v.intValue() != 1) return null;
            return type != null && type.isTextual() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String write(String type, String field, String value) {
        ObjectNode out = JSON.createObjectNode();
        out.put("type", type);
        out.put("v", 1);
        if (field != null) out.put(field, value);
        return out.toString();
    }
}

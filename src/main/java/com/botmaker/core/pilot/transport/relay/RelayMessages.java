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

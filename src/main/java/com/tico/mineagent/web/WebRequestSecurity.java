package com.tico.mineagent.web;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** Loopback is not authentication: browsers and other local programs can reach the listener. */
public final class WebRequestSecurity {
    public static final int MAX_BODY_BYTES = 64 * 1024;
    private WebRequestSecurity() {}
    public static String newToken() {
        byte[] bytes = new byte[32]; new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    public static boolean authenticated(String authorization, String token) {
        if (authorization == null || token == null || token.isBlank() || !authorization.startsWith("Bearer ")) return false;
        return MessageDigest.isEqual(authorization.substring(7).getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }
    public static boolean localAuthority(String host, String origin, int port) {
        String authority = "127.0.0.1:" + port;
        return authority.equals(host) && (origin == null || ("http://" + authority).equals(origin));
    }
    public static String readBody(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) throw new BodyTooLargeException();
        return new String(bytes, StandardCharsets.UTF_8);
    }
    public static final class BodyTooLargeException extends IOException {
        public BodyTooLargeException() { super("Web UI request body exceeds 64 KiB."); }
    }
}

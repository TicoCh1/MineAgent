package com.tico.mineagent.mcp;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Each capability addresses one owner; issuing another player's token never changes its target. */
public final class McpSessionTokens<T> {
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session<T>> tokens = new HashMap<>();
    private final Map<UUID, Session<T>> owners = new HashMap<>();

    public synchronized Session<T> issue(UUID owner, T value) {
        revoke(owner);
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        Session<T> session = new Session<>(owner, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), value);
        tokens.put(session.token(), session);
        owners.put(owner, session);
        return session;
    }

    public synchronized Session<T> resolve(String token) { return tokens.get(token); }
    public synchronized Session<T> forOwner(UUID owner) { return owners.get(owner); }
    public synchronized boolean active(Session<T> session) { return session != null && tokens.get(session.token()) == session; }
    public synchronized int size() { return owners.size(); }
    public synchronized void revoke(UUID owner) {
        Session<T> old = owners.remove(owner);
        if (old != null) tokens.remove(old.token());
    }
    public synchronized void clear() { tokens.clear(); owners.clear(); }

    public record Session<T>(UUID owner, String token, T value) { }
}

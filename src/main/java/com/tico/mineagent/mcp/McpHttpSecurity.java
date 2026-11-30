package com.tico.mineagent.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

public final class McpHttpSecurity {
    public static final int MAX_BODY_BYTES = 8 * 1024 * 1024;
    private McpHttpSecurity() { }

    public static boolean allowsHostAndOrigin(String host, String origin, int port) {
        if (!("127.0.0.1:" + port).equalsIgnoreCase(host) && !("localhost:" + port).equalsIgnoreCase(host)) return false;
        if (origin == null) return true;
        try {
            URI uri = URI.create(origin);
            return "http".equals(uri.getScheme()) && uri.getPort() == port && uri.getUserInfo() == null
                    && ("127.0.0.1".equalsIgnoreCase(uri.getHost()) || "localhost".equalsIgnoreCase(uri.getHost()))
                    && uri.getQuery() == null && uri.getFragment() == null
                    && (uri.getPath() == null || uri.getPath().isEmpty());
        } catch (IllegalArgumentException exception) { return false; }
    }

    public static String token(String authorization, String query) {
        if (authorization != null && authorization.startsWith("Bearer ")) return authorization.substring(7).trim();
        String token = null;
        if (query != null) for (String entry : query.split("&")) {
            String[] pair = entry.split("=", 2);
            if (pair.length == 2 && "token".equals(pair[0])) {
                if (token != null) return null;
                try { token = URLDecoder.decode(pair[1], StandardCharsets.UTF_8); }
                catch (IllegalArgumentException exception) { return null; }
            }
        }
        return token;
    }

    public static byte[] readBody(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) throw new IOException("MCP request body exceeds 8 MiB.");
        return bytes;
    }
}

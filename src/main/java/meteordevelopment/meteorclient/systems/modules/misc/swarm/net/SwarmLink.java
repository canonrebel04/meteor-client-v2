/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm.net;

/**
 * A join address. Accepted text forms:
 * <ul>
 *   <li>{@code swarm://host:port#token} (what {@code .swarm link} prints and copies)</li>
 *   <li>{@code host:port#token}, {@code host:port}, {@code host}</li>
 *   <li>IPv6 in brackets: {@code swarm://[fd7a::1]:6969#token}</li>
 * </ul>
 */
public record SwarmLink(String host, int port, String token) {
    public static final String SCHEME = "swarm://";

    public static SwarmLink parse(String text) {
        if (text == null) throw new IllegalArgumentException("empty link");
        String s = text.trim();
        if (s.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) s = s.substring(SCHEME.length());
        String token = "";
        int hash = s.indexOf('#');
        if (hash >= 0) {
            token = s.substring(hash + 1).trim();
            s = s.substring(0, hash);
        }
        if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty()) throw new IllegalArgumentException("missing host");

        String host;
        int port = SwarmProtocol.DEFAULT_PORT;
        if (s.startsWith("[")) {
            int close = s.indexOf(']');
            if (close < 0) throw new IllegalArgumentException("bad IPv6 host");
            host = s.substring(1, close);
            String rest = s.substring(close + 1);
            if (rest.startsWith(":")) port = parsePort(rest.substring(1));
        } else {
            int colon = s.lastIndexOf(':');
            if (colon >= 0 && s.indexOf(':') == colon) {
                host = s.substring(0, colon);
                port = parsePort(s.substring(colon + 1));
            } else {
                host = s; // bare host or bare IPv6 without port
            }
        }
        if (host.isBlank()) throw new IllegalArgumentException("missing host");
        return new SwarmLink(host, port, token);
    }

    private static int parsePort(String p) {
        int port = Integer.parseInt(p.trim());
        if (port < 1 || port > 65535) throw new IllegalArgumentException("port out of range");
        return port;
    }

    public String address() {
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
    }

    @Override
    public String toString() {
        return SCHEME + address() + (token == null || token.isEmpty() ? "" : "#" + token);
    }

    /** Same link without the secret, safe to print in chat/logs. */
    public String redacted() {
        return SCHEME + address() + (token == null || token.isEmpty() ? "" : "#****");
    }
}

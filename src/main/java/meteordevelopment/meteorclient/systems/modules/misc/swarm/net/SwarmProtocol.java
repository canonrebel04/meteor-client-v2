/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm.net;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Swarm wire protocol v2 constants and auth helpers. Pure Java (no Minecraft types) so it is unit-testable.
 *
 * <p>Framing: one UTF-8 JSON object per line ({@code \n}-terminated), both directions, every frame has a
 * {@code "t"} (type) field. Handshake:
 * <pre>
 * host   -> {"t":"hello","proto":2,"name":"HostName","nonce":"&lt;hex&gt;","auth":true}
 * client -> {"t":"auth","proto":2,"kind":"worker","name":"Bot1","uuid":"...","mac":"&lt;hex hmac&gt;"}
 * host   -> {"t":"welcome","id":"Bot1","role":"...","group":"..."}   or   {"t":"deny","reason":"..."}
 * </pre>
 * The MAC is HMAC-SHA256(key = token, msg = nonce + "|" + name). The token never crosses the wire, a fresh
 * nonce per connection prevents replaying a captured handshake.
 */
public final class SwarmProtocol {
    public static final int VERSION = 2;
    public static final int MAX_FRAME_CHARS = 256 * 1024;
    public static final int HANDSHAKE_TIMEOUT_MS = 10_000;
    public static final int PING_INTERVAL_MS = 5_000;
    public static final int DEAD_AFTER_MS = 20_000;

    public static final String MULTICAST_GROUP = "239.255.83.87";
    public static final int DEFAULT_PORT = 6969;
    public static final int DEFAULT_DISCOVERY_PORT = 6970;
    public static final String BEACON_MAGIC = "meteor-swarm";

    // Frame types
    public static final String HELLO = "hello", AUTH = "auth", WELCOME = "welcome", DENY = "deny";
    public static final String CMD = "cmd", ACK = "ack", STATUS = "status", PING = "ping", PONG = "pong";
    public static final String INTEL = "intel", LEADER = "leader", ASSIGN = "assign", ROSTER = "roster", LOG = "log";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String TOKEN_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"; // no 0/o/1/l/i

    private SwarmProtocol() {}

    public static String newNonce() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /** Short human-typable pairing token, e.g. {@code k7m2-q9xa-4rtp}. */
    public static String newToken() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            if (i > 0 && i % 4 == 0) sb.append('-');
            sb.append(TOKEN_ALPHABET.charAt(RANDOM.nextInt(TOKEN_ALPHABET.length())));
        }
        return sb.toString();
    }

    /** Tokens are compared case-insensitively and ignoring dashes/spaces so they are easy to type. */
    public static String normalizeToken(String token) {
        if (token == null) return "";
        return token.toLowerCase().replaceAll("[\\s-]", "");
    }

    public static String mac(String token, String nonce, String name) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(normalizeToken(token).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] out = mac.doFinal((nonce + "|" + name).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(out);
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    public static boolean verify(String token, String nonce, String name, String presented) {
        if (presented == null) return false;
        byte[] expected = mac(token, nonce, name).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, presented.getBytes(StandardCharsets.UTF_8));
    }
}

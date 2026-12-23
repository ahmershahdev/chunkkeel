package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.EngineException;
import dev.ahmershah.chunkkeel.engine.StorageEngine;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

@Service
final class SignedDownloads {
    private static final long TTL_SECONDS = 300;
    private final byte[] secret = new byte[32];
    private final Clock clock;

    SignedDownloads() { this(Clock.systemUTC()); }

    SignedDownloads(Clock clock) {
        this.clock = clock;
        new SecureRandom().nextBytes(secret);
    }

    Link issue(String namespace, String name, long version) {
        Instant expires = clock.instant().plusSeconds(TTL_SECONDS);
        String payload = encode((namespace + "\n" + name + "\n" + version + "\n" + expires.getEpochSecond()).getBytes(StandardCharsets.UTF_8));
        return new Link("/api/download/signed?token=" + payload + "." + encode(sign(payload)), expires);
    }

    Scope verify(String token) {
        try {
            if (token == null || token.length() > 1024) throw denied();
            String[] segments = token.split("\\.", -1);
            if (segments.length != 2 || !MessageDigest.isEqual(sign(segments[0]), Base64.getUrlDecoder().decode(segments[1]))) throw denied();
            String[] fields = new String(Base64.getUrlDecoder().decode(segments[0]), StandardCharsets.UTF_8).split("\n", -1);
            if (fields.length != 4 || clock.instant().getEpochSecond() >= Long.parseLong(fields[3])) throw denied();
            StorageEngine.validateNamespace(fields[0]);
            StorageEngine.validateName(fields[1]);
            return new Scope(fields[0], fields[1], Long.parseLong(fields[2]));
        } catch (IllegalArgumentException ex) { throw denied(); }
    }

    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException ex) { throw new IllegalStateException("HMAC unavailable", ex); }
    }

    private static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }

    private static EngineException denied() { return new EngineException(EngineException.Kind.NOT_FOUND, "Download link is invalid or expired"); }

    record Link(String url, Instant expires) {}
    record Scope(String namespace, String name, long version) {}
}

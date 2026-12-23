package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.EngineException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class SignedDownloadsTest {
    @Test
    void permitsOnlyAuthenticatedScopeAndExpires() {
        var clock = new MutableClock();
        var service = new SignedDownloads(clock);
        var link = service.issue("operator", "contract.pdf", 2);
        String token = link.url().substring(link.url().indexOf('=') + 1);
        assertEquals(new SignedDownloads.Scope("operator", "contract.pdf", 2), service.verify(token));
        assertThrows(EngineException.class, () -> service.verify(token + "x"));
        assertThrows(EngineException.class, () -> service.verify("x"));
        assertThrows(EngineException.class, () -> service.verify(null));
        assertThrows(EngineException.class, () -> service.verify("x".repeat(1025)));
        String malformed = service.issue("operator", "one\ntwo", 1).url().split("=", 2)[1];
        assertThrows(EngineException.class, () -> service.verify(malformed));
        assertThrows(EngineException.class, () -> new SignedDownloads(clock).verify(token));
        clock.now = link.expires();
        assertThrows(EngineException.class, () -> service.verify(token));
    }

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}

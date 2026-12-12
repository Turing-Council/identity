package com.turingcouncil.identity.signup;

import static com.turingcouncil.identity.signup.SignupGuard.Check;
import static com.turingcouncil.identity.signup.SignupGuard.Link;
import static com.turingcouncil.identity.signup.SignupGuard.Send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class SignupGuardTest {

    final FakeStore store = new FakeStore();
    final SignupGuard guard = new SignupGuard(store, () -> store.now, "realm-1", 300);

    String send(String email, String attempt) {
        SignupGuard.SendResult r = guard.send(email, attempt, "dtu-compass", "https://compass/cb");
        assertEquals(Send.SENT, r.outcome());
        return r.code();
    }

    static String wrong(String code) {
        return code.equals("000000") ? "111111" : "000000";
    }

    @Test
    void codesAreSixRandomDigits() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String c = SignupGuard.newCode();
            assertTrue(c.matches("\\d{6}"), c);
            seen.add(c);
        }
        assertTrue(seen.size() > 190, "codes repeat too often");
    }

    @Test
    void rightCodeConfirmsOnlyItsAttempt() {
        String code = send("s123@student.dtu.dk", "a1");
        assertEquals(Check.EXPIRED, guard.checkCode("s123@student.dtu.dk", "other", code));
        assertEquals(Check.OK, guard.checkCode("S123@Student.DTU.dk ", "a1", " " + code));
    }

    @Test
    void codeExpiresAfterTenMinutes() {
        String code = send("a@dtu.dk", "a1");
        store.now += SignupGuard.CODE_TTL + 1;
        assertEquals(Check.EXPIRED, guard.checkCode("a@dtu.dk", "a1", code));
    }

    @Test
    void fiveWrongTriesThenANewCodeIsNeeded() {
        String code = send("a@dtu.dk", "a1");
        for (int i = 0; i < 4; i++) {
            assertEquals(Check.WRONG, guard.checkCode("a@dtu.dk", "a1", wrong(code)));
        }
        assertEquals(Check.TOO_MANY, guard.checkCode("a@dtu.dk", "a1", wrong(code)));
        assertEquals(Check.TOO_MANY, guard.checkCode("a@dtu.dk", "a1", code));
        // Another address is unaffected.
        String other = send("b@dtu.dk", "b1");
        assertEquals(Check.OK, guard.checkCode("b@dtu.dk", "b1", other));
        // A new code gets five new tries.
        store.now += SignupGuard.RESEND_COOLDOWN;
        String fresh = send("a@dtu.dk", "a1");
        assertEquals(Check.OK, guard.checkCode("a@dtu.dk", "a1", fresh));
    }

    @Test
    void theFifthTryCanStillBeRight() {
        String code = send("a@dtu.dk", "a1");
        for (int i = 0; i < 4; i++) {
            guard.checkCode("a@dtu.dk", "a1", wrong(code));
        }
        assertEquals(Check.OK, guard.checkCode("a@dtu.dk", "a1", code));
    }

    @Test
    void resendWaitsSixtySeconds() {
        send("a@dtu.dk", "a1");
        store.now += 20;
        SignupGuard.SendResult r = guard.send("a@dtu.dk", "a1", null, null);
        assertEquals(Send.COOLDOWN, r.outcome());
        assertEquals(40, r.waitSeconds());
        // Keyed by address, so a new browser session doesn't skip it.
        assertEquals(Send.COOLDOWN, guard.send("a@dtu.dk", "another-session", null, null).outcome());
        store.now += 40;
        send("a@dtu.dk", "a1");
    }

    @Test
    void atMostFiveEmailsPerAddressPerHour() {
        for (int i = 0; i < 5; i++) {
            send("a@dtu.dk", "a1");
            store.now += SignupGuard.RESEND_COOLDOWN;
        }
        SignupGuard.SendResult r = guard.send("a@dtu.dk", "a1", null, null);
        assertEquals(Send.ADDRESS_CAP, r.outcome());
        assertEquals(3600 - 5 * 60, r.waitSeconds());
        send("b@dtu.dk", "b1");
        store.now += r.waitSeconds();
        send("a@dtu.dk", "a1");
    }

    @Test
    void realmWideDailyCap() {
        SignupGuard small = new SignupGuard(store, () -> store.now, "realm-1", 3);
        for (int i = 0; i < 3; i++) {
            assertEquals(Send.SENT, small.send("u" + i + "@dtu.dk", "x" + i, null, null).outcome());
        }
        assertEquals(Send.DAILY_CAP, small.send("u9@dtu.dk", "x9", null, null).outcome());
        assertTrue(small.firstDailyCapHit());
        assertFalse(small.firstDailyCapHit(), "alert once a day");
        assertEquals(Send.SENT, new SignupGuard(store, () -> store.now, "realm-2", 3).send("u9@dtu.dk", "x9", null, null).outcome());
        store.now = (store.now / 86400 + 1) * 86400; // next UTC day
        assertEquals(Send.SENT, small.send("u8@dtu.dk", "x8", null, null).outcome());
    }

    @Test
    void linkIsSingleUseAndReturnsTheStoredAttempt() {
        send("A@dtu.dk", "a1");
        SignupGuard.LinkResult r = guard.consumeLink("a1");
        assertEquals(Link.CONFIRMED, r.outcome());
        assertEquals("a@dtu.dk", r.email());
        assertEquals("dtu-compass", r.clientId());
        assertEquals("https://compass/cb", r.redirectUri());
        assertEquals(Link.ALREADY_USED, guard.consumeLink("a1").outcome());
    }

    @Test
    void usedLinkClosesTheAttemptWhereItStarted() {
        String code = send("a@dtu.dk", "a1");
        guard.consumeLink("a1");
        assertEquals(Check.CLOSED, guard.checkCode("a@dtu.dk", "a1", code));
        store.now += SignupGuard.RESEND_COOLDOWN;
        assertEquals(Send.CLOSED, guard.send("a@dtu.dk", "a1", null, null).outcome());
    }

    @Test
    void codeConfirmationSpendsTheLink() {
        String code = send("a@dtu.dk", "a1");
        assertEquals(Check.OK, guard.checkCode("a@dtu.dk", "a1", code));
        assertEquals(Link.ALREADY_USED, guard.consumeLink("a1").outcome());
    }

    @Test
    void codeAndLinkCannotBothConfirm() {
        String code = send("a@dtu.dk", "a1");
        // The link's POST has claimed the attempt but not yet closed it: the right code still loses.
        assertTrue(store.putIfAbsent("tc-signup:used:a1", SignupGuard.LINK_TTL));
        assertEquals(Check.CLOSED, guard.checkCode("a@dtu.dk", "a1", code));
        // And the other way round: once the code confirmed, the link is spent.
        String other = send("b@dtu.dk", "b1");
        assertEquals(Check.OK, guard.checkCode("b@dtu.dk", "b1", other));
        assertEquals(Link.ALREADY_USED, guard.consumeLink("b1").outcome());
    }

    @Test
    void linkRefusedForUnknownExpiredReplacedOrFinishedAttempts() {
        assertEquals(Link.EXPIRED, guard.consumeLink("never-sent").outcome());
        assertEquals(Link.ALREADY_USED, guard.consumeLink(null).outcome());

        send("b@dtu.dk", "b1");
        store.now += SignupGuard.LINK_TTL + 1;
        assertEquals(Link.EXPIRED, guard.consumeLink("b1").outcome());

        send("c@dtu.dk", "c1");
        assertFalse(guard.linkUsed("c1"));
        guard.finish("c@dtu.dk", "c1");
        assertEquals(Link.ALREADY_USED, guard.consumeLink("c1").outcome());
        assertTrue(guard.linkUsed("c1")); // the tombstone outlives the attempt...
        store.now += SignupGuard.LINK_TTL;
        assertFalse(guard.linkUsed("c1")); // ...until the link's own TTL is over

        send("d@dtu.dk", "d1");
        store.now += SignupGuard.RESEND_COOLDOWN;
        send("d@dtu.dk", "d2"); // a newer attempt for the same address replaces d1
        assertEquals(Link.EXPIRED, guard.consumeLink("d1").outcome());
        assertEquals(Link.CONFIRMED, guard.consumeLink("d2").outcome());
    }

    @Test
    void linkWorksForAnHourAfterItsEmail() {
        String code = send("a@dtu.dk", "a1");
        store.now += 500;
        guard.checkCode("a@dtu.dk", "a1", wrong(code));
        store.now += SignupGuard.LINK_TTL - 501;
        assertEquals(Link.CONFIRMED, guard.consumeLink("a1").outcome());
    }
}

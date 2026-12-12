package com.turingcouncil.identity.signup;

import static com.turingcouncil.identity.signup.SignupGuard.Check;
import static com.turingcouncil.identity.signup.SignupGuard.Link;
import static com.turingcouncil.identity.signup.SignupGuard.Send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class SignupGuardTest {

    final FakeStore store = new FakeStore();
    final SignupGuard guard = new SignupGuard(store, () -> store.now, "realm-1", 300);

    String send(String email, String attempt) {
        SignupGuard.SendResult r = guard.send(email, attempt);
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
        assertFalse(guard.isConfirmed("s123@student.dtu.dk", "a1"));
        assertEquals(Check.OK, guard.checkCode("S123@Student.DTU.dk ", "a1", " " + code));
        assertTrue(guard.isConfirmed("s123@student.dtu.dk", "a1"));
        assertFalse(guard.isConfirmed("s123@student.dtu.dk", "other"));
    }

    @Test
    void codeExpiresAfterTenMinutes() {
        String code = send("a@dtu.dk", "a1");
        store.now += SignupGuard.CODE_TTL + 1;
        assertEquals(Check.EXPIRED, guard.checkCode("a@dtu.dk", "a1", code));
    }

    @Test
    void fiveWrongTriesPerAddressThenANewCodeIsNeeded() {
        String code = send("a@dtu.dk", "a1");
        for (int i = 0; i < 4; i++) {
            assertEquals(Check.WRONG, guard.checkCode("a@dtu.dk", "a1", wrong(code)));
        }
        assertEquals(Check.TOO_MANY, guard.checkCode("a@dtu.dk", "a1", wrong(code)));
        assertEquals(Check.TOO_MANY, guard.checkCode("a@dtu.dk", "a1", code));
        // The counter is per address, not per attempt: another address is unaffected.
        String other = send("b@dtu.dk", "b1");
        assertEquals(Check.OK, guard.checkCode("b@dtu.dk", "b1", other));
        // A new code resets the tries.
        store.now += SignupGuard.RESEND_COOLDOWN;
        String fresh = send("a@dtu.dk", "a1");
        assertEquals(Check.OK, guard.checkCode("a@dtu.dk", "a1", fresh));
    }

    @Test
    void resendWaitsSixtySeconds() {
        send("a@dtu.dk", "a1");
        store.now += 20;
        SignupGuard.SendResult r = guard.send("a@dtu.dk", "a1");
        assertEquals(Send.COOLDOWN, r.outcome());
        assertEquals(40, r.waitSeconds());
        // The cooldown is keyed by address, so a new browser session doesn't skip it.
        assertEquals(Send.COOLDOWN, guard.send("a@dtu.dk", "another-session").outcome());
        store.now += 40;
        send("a@dtu.dk", "a1");
    }

    @Test
    void atMostFiveEmailsPerAddressPerHour() {
        for (int i = 0; i < 5; i++) {
            send("a@dtu.dk", "a1");
            store.now += SignupGuard.RESEND_COOLDOWN;
        }
        SignupGuard.SendResult r = guard.send("a@dtu.dk", "a1");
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
            assertEquals(Send.SENT, small.send("u" + i + "@dtu.dk", "x" + i).outcome());
        }
        assertEquals(Send.DAILY_CAP, small.send("u9@dtu.dk", "x9").outcome());
        assertTrue(small.firstDailyCapHit());
        assertFalse(small.firstDailyCapHit(), "alert once a day");
        // Other realms count separately.
        assertEquals(Send.SENT, new SignupGuard(store, () -> store.now, "realm-2", 3).send("u9@dtu.dk", "x9").outcome());
        store.now = (store.now / 86400 + 1) * 86400; // next UTC day
        assertEquals(Send.SENT, small.send("u9@dtu.dk", "x9").outcome());
    }

    @Test
    void linkIsSingleUse() {
        send("a@dtu.dk", "a1");
        assertEquals(Link.CONFIRMED, guard.confirmLink("a@dtu.dk", "a1"));
        assertTrue(guard.isConfirmed("a@dtu.dk", "a1"));
        assertEquals(Link.ALREADY_USED, guard.confirmLink("a@dtu.dk", "a1"));
    }

    @Test
    void linkWorksForAnHourButNotAfterSignUpFinished() {
        send("a@dtu.dk", "a1");
        store.now += SignupGuard.LINK_TTL - 1;
        assertEquals(Link.CONFIRMED, guard.confirmLink("a@dtu.dk", "a1"));

        send("b@dtu.dk", "b1");
        store.now += SignupGuard.LINK_TTL + 1;
        assertEquals(Link.EXPIRED, guard.confirmLink("b@dtu.dk", "b1"));

        send("c@dtu.dk", "c1");
        guard.finish("c@dtu.dk", "c1");
        assertEquals(Link.ALREADY_USED, guard.confirmLink("c@dtu.dk", "c1"));
        assertFalse(guard.isConfirmed("c@dtu.dk", "c1"));
    }

    @Test
    void wrongCodesKeepTheLinkAlive() {
        String code = send("a@dtu.dk", "a1");
        store.now += 500;
        guard.checkCode("a@dtu.dk", "a1", wrong(code));
        store.now += 3000; // 3500 s after the email: link still valid
        assertEquals(Link.CONFIRMED, guard.confirmLink("a@dtu.dk", "a1"));
    }

    @Test
    void newAttemptForTheSameAddressInvalidatesTheOldOne() {
        String old = send("a@dtu.dk", "a1");
        store.now += SignupGuard.RESEND_COOLDOWN;
        send("a@dtu.dk", "a2");
        assertEquals(Check.EXPIRED, guard.checkCode("a@dtu.dk", "a1", old));
        assertEquals(Link.EXPIRED, guard.confirmLink("a@dtu.dk", "a1"));
        assertNotEquals(Link.ALREADY_USED, guard.confirmLink("a@dtu.dk", "a2"));
    }
}

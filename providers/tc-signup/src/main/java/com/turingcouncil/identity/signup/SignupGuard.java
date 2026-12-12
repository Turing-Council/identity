package com.turingcouncil.identity.signup;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

import org.keycloak.models.SingleUseObjectProvider;

/**
 * Codes, links and limits of the email-first sign-up (ADR-002 "Codes and limits").
 * Everything lives in Keycloak's single-use object store keyed by email address, with a TTL, so a
 * new browser session doesn't reset a limit. No Keycloak session needed: tests pass a fake store.
 *
 * shortcut: get-then-put is not atomic, so two parallel requests can each pass a limit once;
 * fine for spam protection, upgrade to a cache with atomic counters if exact caps matter.
 */
public final class SignupGuard {

    public static final int CODE_TTL = 10 * 60;
    public static final int MAX_TRIES = 5;
    public static final int RESEND_COOLDOWN = 60;
    public static final int EMAILS_PER_ADDRESS_PER_HOUR = 5;
    public static final int LINK_TTL = 60 * 60;
    public static final int DEFAULT_DAILY_CAP = 300;

    public enum Send { SENT, COOLDOWN, ADDRESS_CAP, DAILY_CAP }

    /** {@code code} is set when SENT; {@code waitSeconds} when COOLDOWN or ADDRESS_CAP. */
    public record SendResult(Send outcome, String code, long waitSeconds) {}

    public enum Check { OK, WRONG, TOO_MANY, EXPIRED }

    public enum Link { CONFIRMED, ALREADY_USED, EXPIRED }

    private static final String P = "tc-signup:";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SingleUseObjectProvider store;
    private final LongSupplier now;
    private final String realmId;
    private final int dailyCap;

    public SignupGuard(SingleUseObjectProvider store, LongSupplier now, String realmId, int dailyCap) {
        this.store = store;
        this.now = now;
        this.realmId = realmId;
        this.dailyCap = dailyCap;
    }

    public static String normalize(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    static String newCode() {
        return String.format("%06d", RANDOM.nextInt(1_000_000));
    }

    /**
     * Checks the limits, counts one email and starts (or restarts) the attempt with a fresh code.
     * Call it for every sign-up email, also the "already registered" one, so both look the same.
     */
    public SendResult send(String email, String attemptId) {
        long t = now.getAsLong();
        String sentKey = P + "sent:" + realmId + ":" + normalize(email);
        Map<String, String> sent = store.get(sentKey);
        long windowStart = sent == null ? t : num(sent, "start");
        int count = sent == null ? 0 : (int) num(sent, "count");
        long last = sent == null ? 0 : num(sent, "last");

        if (sent != null && t - last < RESEND_COOLDOWN) {
            return new SendResult(Send.COOLDOWN, null, RESEND_COOLDOWN - (t - last));
        }
        if (count >= EMAILS_PER_ADDRESS_PER_HOUR) {
            return new SendResult(Send.ADDRESS_CAP, null, windowStart + 3600 - t);
        }
        String dayKey = P + "day:" + realmId + ":" + (t / 86400);
        Map<String, String> day = store.get(dayKey);
        int dayCount = day == null ? 0 : (int) num(day, "count");
        if (dayCount >= dailyCap) {
            return new SendResult(Send.DAILY_CAP, null, 0);
        }

        store.put(dayKey, 2 * 86400, Map.of("count", Long.toString(dayCount + 1)));
        store.put(sentKey, Math.max(1, windowStart + 3600 - t), Map.of(
                "start", Long.toString(windowStart),
                "count", Integer.toString(count + 1),
                "last", Long.toString(t)));

        String code = newCode();
        store.put(attemptKey(email), LINK_TTL, Map.of(
                "attempt", attemptId,
                "code", code,
                "codeExp", Long.toString(t + CODE_TTL),
                "tries", "0",
                "confirmed", "false"));
        return new SendResult(Send.SENT, code, 0);
    }

    /** True exactly once per day, the first time the daily cap is hit: the moment to alert admins. */
    public boolean firstDailyCapHit() {
        return store.putIfAbsent(P + "day-alert:" + realmId + ":" + (now.getAsLong() / 86400), 2 * 86400);
    }

    public Check checkCode(String email, String attemptId, String code) {
        String key = attemptKey(email);
        Map<String, String> a = store.get(key);
        long t = now.getAsLong();
        if (a == null || !attemptId.equals(a.get("attempt")) || t > num(a, "codeExp")) {
            return Check.EXPIRED;
        }
        int tries = (int) num(a, "tries");
        if (tries >= MAX_TRIES) {
            return Check.TOO_MANY;
        }
        String typed = code == null ? "" : code.replaceAll("\\s", "");
        if (MessageDigest.isEqual(typed.getBytes(StandardCharsets.UTF_8), a.get("code").getBytes(StandardCharsets.UTF_8))) {
            update(key, a, "confirmed", "true");
            return Check.OK;
        }
        update(key, a, "tries", Integer.toString(tries + 1));
        return tries + 1 >= MAX_TRIES ? Check.TOO_MANY : Check.WRONG;
    }

    /** The confirm link: single use, and only for the attempt it was sent for. */
    public Link confirmLink(String email, String attemptId) {
        if (!store.putIfAbsent(usedKey(attemptId), LINK_TTL)) {
            return Link.ALREADY_USED;
        }
        String key = attemptKey(email);
        Map<String, String> a = store.get(key);
        if (a == null || !attemptId.equals(a.get("attempt"))) {
            return Link.EXPIRED;
        }
        update(key, a, "confirmed", "true");
        return Link.CONFIRMED;
    }

    /** Whether this attempt was confirmed by code or link (the "I've clicked the link" button). */
    public boolean isConfirmed(String email, String attemptId) {
        Map<String, String> a = store.get(attemptKey(email));
        return a != null && attemptId.equals(a.get("attempt")) && "true".equals(a.get("confirmed"));
    }

    /** Sign-up done: drop the attempt and burn its link, so a later click says "already used". */
    public void finish(String email, String attemptId) {
        store.remove(attemptKey(email));
        store.putIfAbsent(usedKey(attemptId), LINK_TTL);
    }

    private void update(String key, Map<String, String> a, String field, String value) {
        Map<String, String> next = new HashMap<>(a);
        next.put(field, value);
        // The attempt lives as long as the link: LINK_TTL from its last email (codeExp is 10 min after it).
        long ttl = num(a, "codeExp") - CODE_TTL + LINK_TTL - now.getAsLong();
        store.put(key, Math.max(1, ttl), next);
    }

    private String attemptKey(String email) {
        return P + "attempt:" + realmId + ":" + normalize(email);
    }

    private static String usedKey(String attemptId) {
        return P + "used:" + attemptId;
    }

    private static long num(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? 0 : Long.parseLong(v);
    }
}

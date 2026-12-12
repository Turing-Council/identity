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
 * The cooldown and the 5 tries are claimed with putIfAbsent, so parallel requests can't beat them.
 *
 * shortcut: the hourly and daily counters are get-then-put, so parallel requests can each pass
 * them once; fine for spam protection (the atomic cooldown already serialises one address).
 */
public final class SignupGuard {

    public static final int CODE_TTL = 10 * 60;
    public static final int MAX_TRIES = 5;
    public static final int RESEND_COOLDOWN = 60;
    public static final int EMAILS_PER_ADDRESS_PER_HOUR = 5;
    public static final int LINK_TTL = 60 * 60;
    public static final int DEFAULT_DAILY_CAP = 300;

    /** CLOSED: the link of this attempt was used, so it can only be finished where the link was opened. */
    public enum Send { SENT, COOLDOWN, ADDRESS_CAP, DAILY_CAP, CLOSED }

    /** {@code code} is set when SENT; {@code waitSeconds} when COOLDOWN or ADDRESS_CAP. */
    public record SendResult(Send outcome, String code, long waitSeconds) {}

    public enum Check { OK, WRONG, TOO_MANY, EXPIRED, CLOSED }

    public enum Link { CONFIRMED, ALREADY_USED, EXPIRED }

    /** When CONFIRMED: the attempt's address and the client sign-up started from. */
    public record LinkResult(Link outcome, String email, String clientId, String redirectUri) {}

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
    public SendResult send(String email, String attemptId, String clientId, String redirectUri) {
        long t = now.getAsLong();
        String address = normalize(email);
        Map<String, String> current = store.get(attemptKey(address));
        if (current != null && attemptId.equals(current.get("attempt")) && "true".equals(current.get("linkUsed"))) {
            return new SendResult(Send.CLOSED, null, 0);
        }
        String sentKey = P + "sent:" + realmId + ":" + address;
        Map<String, String> sent = store.get(sentKey);
        if (!store.putIfAbsent(P + "cool:" + realmId + ":" + address, RESEND_COOLDOWN)) {
            long last = sent == null ? t : num(sent, "last");
            return new SendResult(Send.COOLDOWN, null, Math.max(1, RESEND_COOLDOWN - (t - last)));
        }
        long windowStart = sent == null ? t : num(sent, "start");
        int count = sent == null ? 0 : (int) num(sent, "count");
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
        Map<String, String> a = new HashMap<>();
        a.put("attempt", attemptId);
        a.put("email", address);
        a.put("code", code);
        a.put("codeExp", Long.toString(t + CODE_TTL));
        a.put("linkUsed", "false");
        if (clientId != null) a.put("clientId", clientId);
        if (redirectUri != null) a.put("redirectUri", redirectUri);
        store.put(attemptKey(address), LINK_TTL, a);
        store.put(linkKey(attemptId), LINK_TTL, Map.of("email", address));
        return new SendResult(Send.SENT, code, 0);
    }

    /** True exactly once per day, the first time the daily cap is hit: the moment to alert admins. */
    public boolean firstDailyCapHit() {
        return store.putIfAbsent(P + "day-alert:" + realmId + ":" + (now.getAsLong() / 86400), 2 * 86400);
    }

    public Check checkCode(String email, String attemptId, String code) {
        Map<String, String> a = store.get(attemptKey(normalize(email)));
        if (a == null || !attemptId.equals(a.get("attempt"))) {
            return Check.EXPIRED;
        }
        if ("true".equals(a.get("linkUsed"))) {
            return Check.CLOSED;
        }
        if (now.getAsLong() > num(a, "codeExp")) {
            return Check.EXPIRED;
        }
        // Claim one of MAX_TRIES slots for this code (codeExp tells codes apart); none free = too many.
        int slot = 0;
        for (int n = 1; n <= MAX_TRIES && slot == 0; n++) {
            if (store.putIfAbsent(P + "try:" + attemptId + ":" + a.get("codeExp") + ":" + n, CODE_TTL)) {
                slot = n;
            }
        }
        if (slot == 0) {
            return Check.TOO_MANY;
        }
        String typed = code == null ? "" : code.replaceAll("\\s", "");
        if (MessageDigest.isEqual(typed.getBytes(StandardCharsets.UTF_8), a.get("code").getBytes(StandardCharsets.UTF_8))) {
            // Spend the link; if the link already claimed it, the link wins and the code can't also confirm.
            return store.putIfAbsent(usedKey(attemptId), LINK_TTL) ? Check.OK : Check.CLOSED;
        }
        return slot >= MAX_TRIES ? Check.TOO_MANY : Check.WRONG;
    }

    /**
     * The confirm link (POST only): single use, for the attempt it was sent for. Closes the attempt
     * in the browser that started it, so only the browser that opened the link can finish.
     */
    public LinkResult consumeLink(String attemptId) {
        if (attemptId == null || !store.putIfAbsent(usedKey(attemptId), LINK_TTL)) {
            return new LinkResult(Link.ALREADY_USED, null, null, null);
        }
        Map<String, String> ptr = store.get(linkKey(attemptId));
        Map<String, String> a = ptr == null ? null : store.get(attemptKey(ptr.get("email")));
        if (a == null || !attemptId.equals(a.get("attempt"))) {
            return new LinkResult(Link.EXPIRED, null, null, null);
        }
        Map<String, String> next = new HashMap<>(a);
        next.put("linkUsed", "true");
        long ttl = num(a, "codeExp") - CODE_TTL + LINK_TTL - now.getAsLong(); // LINK_TTL from its last email
        store.put(attemptKey(a.get("email")), Math.max(1, ttl), next);
        return new LinkResult(Link.CONFIRMED, a.get("email"), a.get("clientId"), a.get("redirectUri"));
    }

    /** The address a link's attempt was sent to (for the confirm page), or null if it's gone. */
    public String emailOf(String attemptId) {
        Map<String, String> ptr = attemptId == null ? null : store.get(linkKey(attemptId));
        return ptr == null ? null : ptr.get("email");
    }

    /** True once the link (or the code) spent this attempt; the mark outlives the attempt for the link's TTL. */
    public boolean linkUsed(String attemptId) {
        return attemptId != null && store.contains(usedKey(attemptId));
    }

    /** Sign-up done: drop the attempt and burn its link, so a later click says "already used". */
    public void finish(String email, String attemptId) {
        store.remove(attemptKey(normalize(email)));
        store.remove(linkKey(attemptId));
        store.putIfAbsent(usedKey(attemptId), LINK_TTL);
    }

    private String attemptKey(String address) {
        return P + "attempt:" + realmId + ":" + address;
    }

    private static String linkKey(String attemptId) {
        return P + "link:" + attemptId;
    }

    private static String usedKey(String attemptId) {
        return P + "used:" + attemptId;
    }

    private static long num(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? 0 : Long.parseLong(v);
    }
}

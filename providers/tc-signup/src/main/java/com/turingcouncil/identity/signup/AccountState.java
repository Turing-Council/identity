package com.turingcouncil.identity.signup;

/** What an existing user row means for a new sign-up with the same email (ADR-002 §1). */
public enum AccountState {
    /** No account: sign up normally. */
    NONE,
    /** Left over from the old flow (never verified, no password or other way to sign in): counts as not registered, replaced at sign-up. */
    REPLACEABLE,
    /** A real account: the email says "you already have an account". */
    REGISTERED;

    public static AccountState of(boolean exists, boolean emailVerified, boolean hasCredential) {
        if (!exists) return NONE;
        return emailVerified || hasCredential ? REGISTERED : REPLACEABLE;
    }
}

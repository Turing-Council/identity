package com.turingcouncil.identity.signup;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AccountStateTest {

    @Test
    void noAccount() {
        assertEquals(AccountState.NONE, AccountState.of(false, false, false));
    }

    @Test
    void verifiedOrAbleToSignInIsAlreadyRegistered() {
        assertEquals(AccountState.REGISTERED, AccountState.of(true, true, true));
        assertEquals(AccountState.REGISTERED, AccountState.of(true, true, false)); // e.g. Microsoft-only
        assertEquals(AccountState.REGISTERED, AccountState.of(true, false, true)); // unverified with a password
    }

    @Test
    void neverVerifiedWithoutPasswordCountsAsNotRegistered() {
        assertEquals(AccountState.REPLACEABLE, AccountState.of(true, false, false));
    }
}

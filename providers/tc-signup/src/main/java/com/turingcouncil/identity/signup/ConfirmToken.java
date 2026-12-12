package com.turingcouncil.identity.signup;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.keycloak.representations.JsonWebToken;

/**
 * The confirm link's token: the sign-up attempt id (the stored attempt holds the email), signed
 * with the realm's internal (HMAC) key by Keycloak's token manager. Not an action token: those need an existing user (ADR-002).
 */
public class ConfirmToken extends JsonWebToken {

    public static final String TYPE = "tc-signup-confirm";

    @JsonProperty("attempt")
    public String attempt;

    public ConfirmToken() {}

    public ConfirmToken(String issuer, String attempt) {
        this.attempt = attempt;
        type(TYPE);
        issuer(issuer);
        issuedNowWithTTL(SignupGuard.LINK_TTL);
    }
}

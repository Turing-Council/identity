package com.turingcouncil.identity.signup;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.keycloak.representations.JsonWebToken;

/**
 * The confirm link's token: email + sign-up attempt id, signed with the realm's internal (HMAC)
 * key by Keycloak's token manager. Not an action token: those need an existing user (ADR-002).
 */
public class ConfirmToken extends JsonWebToken {

    public static final String TYPE = "tc-signup-confirm";

    @JsonProperty("email")
    public String email;

    @JsonProperty("attempt")
    public String attempt;

    public ConfirmToken() {}

    public ConfirmToken(String issuer, String email, String attempt) {
        this.email = email;
        this.attempt = attempt;
        type(TYPE);
        issuer(issuer);
        issuedNowWithTTL(SignupGuard.LINK_TTL);
    }
}

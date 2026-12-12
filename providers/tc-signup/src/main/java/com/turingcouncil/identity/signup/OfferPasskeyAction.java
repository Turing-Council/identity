package com.turingcouncil.identity.signup;

import org.keycloak.Config;
import org.keycloak.authentication.RequiredActionContext;
import org.keycloak.authentication.RequiredActionFactory;
import org.keycloak.authentication.RequiredActionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.UserModel;

/**
 * ADR-002 §1 step 4: "Add a passkey?" once after sign-up. Keycloak's own passkey registration
 * can't be skipped, so this skippable page comes first and hands over to it on "Add passkey".
 */
public class OfferPasskeyAction implements RequiredActionProvider, RequiredActionFactory {

    public static final String ID = "tc-offer-passkey";
    public static final String OFFERED_ATTRIBUTE = "tc.passkey-offered";
    static final String KEYCLOAK_PASSKEY_ACTION = "webauthn-register-passwordless";

    @Override
    public void evaluateTriggers(RequiredActionContext c) {
        // Added to the user by the sign-up step (or as a realm default action); nothing to evaluate.
    }

    @Override
    public void requiredActionChallenge(RequiredActionContext c) {
        UserModel user = c.getUser();
        boolean hasPasskey = user.credentialManager().getStoredCredentialsByTypeStream("webauthn-passwordless").findAny().isPresent();
        if (user.getFirstAttribute(OFFERED_ATTRIBUTE) != null || hasPasskey) {
            c.success();
            return;
        }
        c.challenge(c.form().createForm("tc-offer-passkey.ftl"));
    }

    @Override
    public void processAction(RequiredActionContext c) {
        c.getUser().setSingleAttribute(OFFERED_ATTRIBUTE, "true");
        if ("add".equals(c.getHttpRequest().getDecodedFormParameters().getFirst("answer"))) {
            // On the sign-in only, not the user: if the browser fails, it isn't asked again next time.
            c.getAuthenticationSession().addRequiredAction(KEYCLOAK_PASSKEY_ACTION);
        }
        c.success();
    }

    @Override
    public String getDisplayText() {
        return "TC: offer a passkey after sign-up";
    }

    @Override
    public RequiredActionProvider create(KeycloakSession session) {
        return this;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public void init(Config.Scope config) {
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
    }

    @Override
    public void close() {
    }
}

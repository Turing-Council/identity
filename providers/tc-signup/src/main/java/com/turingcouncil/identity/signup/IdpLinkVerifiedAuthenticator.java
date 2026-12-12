package com.turingcouncil.identity.signup;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.authentication.authenticators.broker.AbstractIdpAuthenticator;
import org.keycloak.authentication.authenticators.broker.util.ExistingUserInfo;
import org.keycloak.authentication.authenticators.broker.util.SerializedBrokeredIdentityContext;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.events.Details;
import org.keycloak.events.EventType;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.provider.ProviderConfigProperty;

/**
 * First-broker-login step (ADR-002 §3), run before review profile so it sees the email exactly as the
 * IdP returned it, not one edited on "About you". For an allow-listed IdP that the realm trusts for
 * email (Microsoft, locked to DTU's tenant): an account with that email and emailVerified is linked
 * (as Keycloak's idp-auto-link); a never-verified account with no way to sign in is deleted so the
 * account is created fresh; anything else falls through (attempted) to the next alternative.
 */
public class IdpLinkVerifiedAuthenticator extends AbstractIdpAuthenticator implements AuthenticatorFactory {

    public static final String ID = "tc-idp-link-verified";
    public static final String CONFIG_ALIASES = "idpAliases";
    static final String DEFAULT_ALIASES = "microsoft";
    static final String DETAIL = "tc_idp_link";

    private static final Logger LOG = Logger.getLogger(IdpLinkVerifiedAuthenticator.class);

    @Override
    protected void authenticateImpl(AuthenticationFlowContext c, SerializedBrokeredIdentityContext serialized, BrokeredIdentityContext broker) {
        IdentityProviderModel idp = broker.getIdpConfig();
        String email = broker.getEmail();
        // Only an IdP whose emails someone we trust controls; never one added later by accident.
        if (!allowed(c.getAuthenticatorConfig(), idp.getAlias()) || !Boolean.TRUE.equals(idp.isTrustEmail())
                || email == null || email.isBlank()) {
            c.attempted();
            return;
        }
        email = email.trim().toLowerCase(Locale.ROOT);
        KeycloakSession session = c.getSession();
        RealmModel realm = c.getRealm();
        UserModel existing = session.users().getUserByEmail(realm, email);
        if (existing != null && existing.isEmailVerified()) {
            LOG.infof("Linking %s sign-in to verified account %s in realm %s", idp.getAlias(), existing.getId(), realm.getName());
            c.getAuthenticationSession().setAuthNote(EXISTING_USER_INFO,
                    new ExistingUserInfo(existing.getId(), UserModel.EMAIL, email).serialize());
            event(c, EventType.IDENTITY_PROVIDER_FIRST_LOGIN, existing, idp, email, "linked_verified");
            c.setUser(existing);
            c.success();
            return;
        }
        if (EmailCodeAuthenticator.state(session, realm, existing) == AccountState.REPLACEABLE) {
            LOG.infof("Replacing never-verified account %s in realm %s with a %s sign-in", existing.getId(), realm.getName(), idp.getAlias());
            event(c, EventType.DELETE_ACCOUNT, existing, idp, email, "replaced_unverified");
            session.users().removeUser(realm, existing);
        }
        c.attempted();
    }

    @Override
    protected void actionImpl(AuthenticationFlowContext c, SerializedBrokeredIdentityContext serialized, BrokeredIdentityContext broker) {
        authenticateImpl(c, serialized, broker);
    }

    static boolean allowed(AuthenticatorConfigModel config, String alias) {
        String v = config == null || config.getConfig() == null ? null : config.getConfig().get(CONFIG_ALIASES);
        return Arrays.stream((v == null ? DEFAULT_ALIASES : v).split(",")).map(String::trim).anyMatch(a -> a.equals(alias));
    }

    private static void event(AuthenticationFlowContext c, EventType type, UserModel user, IdentityProviderModel idp, String email, String outcome) {
        c.getEvent().clone().event(type).user(user).detail(Details.IDENTITY_PROVIDER, idp.getAlias())
                .detail(Details.EMAIL, email).detail(DETAIL, outcome).success();
    }

    @Override
    public boolean requiresUser() {
        return false;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return false;
    }

    // ---- AuthenticatorFactory ----

    @Override
    public Authenticator create(KeycloakSession session) {
        return this;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getDisplayType() {
        return "TC: link verified account";
    }

    @Override
    public String getHelpText() {
        return "First broker login, before review profile: links an account whose email is verified, replaces a never-verified one (ADR-002 §3).";
    }

    @Override
    public String getReferenceCategory() {
        return null;
    }

    @Override
    public boolean isConfigurable() {
        return true;
    }

    @Override
    public AuthenticationExecutionModel.Requirement[] getRequirementChoices() {
        return new AuthenticationExecutionModel.Requirement[] {
                AuthenticationExecutionModel.Requirement.ALTERNATIVE, AuthenticationExecutionModel.Requirement.DISABLED};
    }

    @Override
    public boolean isUserSetupAllowed() {
        return false;
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return List.of(new ProviderConfigProperty(CONFIG_ALIASES, "Identity providers",
                "Comma-separated IdP aliases this step may link for. Only IdPs whose emails a trusted party controls.",
                ProviderConfigProperty.STRING_TYPE, DEFAULT_ALIASES));
    }

    @Override
    public void init(Config.Scope config) {
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
    }
}

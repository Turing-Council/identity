package com.turingcouncil.identity.signup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.authenticators.broker.AbstractIdpAuthenticator;
import org.keycloak.authentication.authenticators.broker.util.ExistingUserInfo;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.credential.CredentialModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.FederatedIdentityModel;
import org.keycloak.models.UserProvider;
import org.keycloak.sessions.AuthenticationSessionModel;

/** Who a first Microsoft sign-in may link to, or replace (ADR-002 §3). */
class IdpLinkVerifiedAuthenticatorTest {

    static final String EMAIL = "s123@student.dtu.dk";
    /** tofu/main.tf dtu_email_pattern, as the realm passes it. */
    static final String DTU = "(?i)^[^@\\s]+@(student\\.)?dtu\\.dk$";

    final Map<String, String> notes = new HashMap<>();
    final KeycloakSession session = mock(KeycloakSession.class);
    final RealmModel realm = mock(RealmModel.class);
    final UserProvider users = mock(UserProvider.class);
    final UserModel existing = mock(UserModel.class, RETURNS_DEEP_STUBS);
    final EventBuilder event = mock(EventBuilder.class, RETURNS_SELF);
    final AuthenticationFlowContext c = mock(AuthenticationFlowContext.class);
    final IdentityProviderModel idp = enabled();
    final BrokeredIdentityContext broker = new BrokeredIdentityContext("ms-id", idp);
    final AuthenticatorConfigModel config = new AuthenticatorConfigModel();
    final IdpLinkVerifiedAuthenticator step = new IdpLinkVerifiedAuthenticator();

    static IdentityProviderModel enabled() {
        IdentityProviderModel m = new IdentityProviderModel();
        m.setEnabled(true);
        return m;
    }

    @BeforeEach
    void setUp() {
        when(session.users()).thenReturn(users);
        when(c.getSession()).thenReturn(session);
        when(c.getRealm()).thenReturn(realm);
        when(c.getEvent()).thenReturn(event);
        AuthenticationSessionModel s = mock(AuthenticationSessionModel.class);
        org.mockito.Mockito.doAnswer(i -> notes.put(i.getArgument(0), i.getArgument(1))).when(s).setAuthNote(anyString(), anyString());
        when(c.getAuthenticationSession()).thenReturn(s);
        idp.setAlias("microsoft");
        idp.setTrustEmail(true);
        broker.setEmail(EMAIL);
        config.setConfig(new HashMap<>(Map.of(IdpLinkVerifiedAuthenticator.CONFIG_EMAIL_PATTERN, DTU)));
        when(c.getAuthenticatorConfig()).thenReturn(config);
        when(existing.isEnabled()).thenReturn(true);
        when(existing.getId()).thenReturn("u-1");
        when(existing.credentialManager().getStoredCredentialsStream()).thenAnswer(i -> Stream.empty());
        when(users.getFederatedIdentitiesStream(realm, existing)).thenAnswer(i -> Stream.empty());
    }

    void run() {
        step.authenticateImpl(c, null, broker);
    }

    @Test
    void verifiedAccountIsLinked() {
        when(users.getUserByEmail(realm, EMAIL)).thenReturn(existing);
        when(existing.isEmailVerified()).thenReturn(true);
        run();
        var order = inOrder(c, event);
        order.verify(c).setUser(existing);
        order.verify(event).success(); // the "linked" event only once the user is set
        order.verify(c).success();
        verify(c, never()).attempted();
        ExistingUserInfo info = ExistingUserInfo.deserialize(notes.get(AbstractIdpAuthenticator.EXISTING_USER_INFO));
        assertEquals("u-1", info.getExistingUserId());
        assertEquals(EMAIL, info.getDuplicateAttributeValue());
        verify(event).event(EventType.IDENTITY_PROVIDER_FIRST_LOGIN);
        verify(event).detail(IdpLinkVerifiedAuthenticator.DETAIL, "linked_verified");
        verify(users, never()).removeUser(any(), any());
    }

    @Test
    void neverVerifiedAccountWithoutCredentialsIsReplaced() {
        when(users.getUserByEmail(realm, EMAIL)).thenReturn(existing);
        run();
        var order = inOrder(users, c);
        order.verify(users).removeUser(realm, existing);
        order.verify(c).attempted(); // creation continues in the next alternative
        verify(c, never()).setUser(any());
        verify(event).event(EventType.DELETE_ACCOUNT);
    }

    @Test
    void unverifiedAccountWithPasswordFallsThroughToPassword() {
        when(users.getUserByEmail(realm, EMAIL)).thenReturn(existing);
        when(existing.credentialManager().getStoredCredentialsStream()).thenAnswer(i -> Stream.of(new CredentialModel()));
        run();
        verify(c).attempted();
        verify(c, never()).setUser(any());
        verify(c, never()).success();
        verify(users, never()).removeUser(any(), any());
        assertNull(notes.get(AbstractIdpAuthenticator.EXISTING_USER_INFO));
    }

    @Test
    void noAccountFallsThroughToCreate() {
        run();
        verify(c).attempted();
        verify(c, never()).setUser(any());
    }

    @Test
    void otherIdentityProviderIsNeverLinked() {
        idp.setAlias("github");
        when(users.getUserByEmail(eq(realm), anyString())).thenReturn(existing);
        when(existing.isEmailVerified()).thenReturn(true);
        run();
        verify(c).attempted();
        verify(c, never()).setUser(any());
        verify(users, never()).getUserByEmail(any(), any());
    }

    @Test
    void configuredAliasListIsHonoured() {
        AuthenticatorConfigModel config = new AuthenticatorConfigModel();
        config.setConfig(Map.of(IdpLinkVerifiedAuthenticator.CONFIG_ALIASES, "entra, microsoft"));
        assertEquals(true, IdpLinkVerifiedAuthenticator.allowed(config, "microsoft"));
        assertEquals(false, IdpLinkVerifiedAuthenticator.allowed(config, "github"));
        assertEquals(true, IdpLinkVerifiedAuthenticator.allowed(null, "microsoft"));
        assertEquals(false, IdpLinkVerifiedAuthenticator.allowed(null, "microsoft-other"));
    }

    @Test
    void untrustedEmailIsNeverLinked() {
        idp.setTrustEmail(false);
        run();
        verify(c).attempted();
        verify(users, never()).getUserByEmail(any(), any());
    }

    @Test
    void emailIsLowercasedBeforeLookup() {
        broker.setEmail(" S123@Student.DTU.dk ");
        when(users.getUserByEmail(realm, EMAIL)).thenReturn(existing);
        when(existing.isEmailVerified()).thenReturn(true);
        run();
        verify(users).getUserByEmail(realm, EMAIL);
        verify(c).setUser(existing);
    }

    @Test
    void guestWithNonDtuAddressIsNeitherLinkedNorReplaced() {
        broker.setEmail("someone@gmail.com"); // B2B guest in DTU's tenant
        run();
        verify(c).attempted();
        verify(users, never()).getUserByEmail(any(), any());
        verify(users, never()).removeUser(any(), any());
    }

    @Test
    void noEmailPatternConfiguredMeansTheStepNeverActs() {
        config.setConfig(Map.of());
        when(users.getUserByEmail(realm, EMAIL)).thenReturn(existing);
        when(existing.isEmailVerified()).thenReturn(true);
        run();
        verify(c).attempted();
        verify(c, never()).setUser(any());
    }

    @Test
    void unverifiedAccountWithLinkedIdpIsNotDeleted() {
        when(users.getUserByEmail(realm, EMAIL)).thenReturn(existing);
        when(users.getFederatedIdentitiesStream(realm, existing))
                .thenAnswer(i -> Stream.of(new FederatedIdentityModel("github", "gh-1", "s123")));
        run();
        verify(c).attempted();
        verify(users, never()).removeUser(any(), any());
        verify(c, never()).setUser(any());
    }

    @Test
    void disabledVerifiedAccountIsNotLinked() {
        when(users.getUserByEmail(realm, EMAIL)).thenReturn(existing);
        when(existing.isEmailVerified()).thenReturn(true);
        when(existing.isEnabled()).thenReturn(false);
        run();
        verify(c).attempted();
        verify(c, never()).setUser(any());
        verify(c, never()).success();
        assertNull(notes.get(AbstractIdpAuthenticator.EXISTING_USER_INFO));
    }

    @Test
    void disabledNeverVerifiedAccountIsNotDeleted() {
        when(users.getUserByEmail(realm, EMAIL)).thenReturn(existing);
        when(existing.isEnabled()).thenReturn(false);
        run();
        verify(c).attempted();
        verify(users, never()).removeUser(any(), any());
    }
}

package com.turingcouncil.identity.signup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.core.MultivaluedHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.email.EmailTemplateProvider;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.policy.PasswordPolicyManagerProvider;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.userprofile.UserProfile;
import org.keycloak.userprofile.UserProfileContext;
import org.keycloak.userprofile.UserProfileProvider;

/** The security paths of the sign-up step, with Keycloak mocked only as far as the step touches it. */
class EmailCodeAuthenticatorTest {

    static final String EMAIL = "s123@student.dtu.dk";

    final FakeStore store = new FakeStore();
    final Map<String, String> notes = new HashMap<>();
    final MultivaluedHashMap<String, String> form = new MultivaluedHashMap<>();
    final KeycloakSession session = mock(KeycloakSession.class, RETURNS_DEEP_STUBS);
    final RealmModel realm = mock(RealmModel.class);
    final UserProvider users = mock(UserProvider.class);
    final UserProfile profile = mock(UserProfile.class);
    final UserModel created = mock(UserModel.class, RETURNS_DEEP_STUBS);
    final EmailTemplateProvider mail = mock(EmailTemplateProvider.class, RETURNS_SELF);
    final EventBuilder event = mock(EventBuilder.class, RETURNS_SELF);
    final AuthenticationFlowContext c = mock(AuthenticationFlowContext.class, RETURNS_DEEP_STUBS);
    final EmailCodeAuthenticator step = new EmailCodeAuthenticator();

    @BeforeEach
    void setUp() throws Exception {
        when(realm.getId()).thenReturn("realm-1");
        when(realm.getName()).thenReturn("turing-council");
        org.mockito.Mockito.doReturn(store).when(session).getProvider(SingleUseObjectProvider.class);
        when(session.users()).thenReturn(users);
        UserProfileProvider profiles = mock(UserProfileProvider.class);
        org.mockito.Mockito.doReturn(profiles).when(session).getProvider(UserProfileProvider.class);
        when(profiles.create(eq(UserProfileContext.REGISTRATION), anyMap())).thenReturn(profile);
        when(profile.create()).thenReturn(created);
        org.mockito.Mockito.doReturn(mock(PasswordPolicyManagerProvider.class)).when(session).getProvider(PasswordPolicyManagerProvider.class);
        org.mockito.Mockito.doReturn(mail).when(session).getProvider(EmailTemplateProvider.class);
        when(session.getContext().getUri().getBaseUri()).thenReturn(URI.create("https://id.example/"));
        when(session.tokens().encode(any())).thenReturn("signed-token");

        AuthenticationSessionModel s = mock(AuthenticationSessionModel.class);
        when(s.getAuthNote(anyString())).thenAnswer(i -> notes.get(i.<String>getArgument(0)));
        org.mockito.Mockito.doAnswer(i -> notes.put(i.getArgument(0), i.getArgument(1))).when(s).setAuthNote(anyString(), anyString());
        org.mockito.Mockito.doAnswer(i -> notes.remove(i.<String>getArgument(0))).when(s).removeAuthNote(anyString());
        ClientModel client = mock(ClientModel.class);
        when(client.getClientId()).thenReturn("dtu-compass");
        when(s.getClient()).thenReturn(client);
        when(s.getRedirectUri()).thenReturn("https://compass.example/cb");

        when(c.getSession()).thenReturn(session);
        when(c.getRealm()).thenReturn(realm);
        when(c.getAuthenticationSession()).thenReturn(s);
        when(c.getAuthenticatorConfig()).thenReturn(null);
        when(c.getHttpRequest().getDecodedFormParameters()).thenReturn(form);
        when(c.form()).thenReturn(mock(LoginFormsProvider.class, RETURNS_SELF));
        when(c.getEvent()).thenReturn(event);
    }

    UserModel existing(boolean verified) {
        UserModel u = mock(UserModel.class, RETURNS_DEEP_STUBS);
        when(u.isEmailVerified()).thenReturn(verified);
        when(users.getUserByEmail(realm, EMAIL)).thenReturn(u);
        return u;
    }

    void post(String... kv) {
        form.clear();
        for (int i = 0; i < kv.length; i += 2) form.add(kv[i], kv[i + 1]);
        step.action(c);
    }

    void startedAttempt(boolean confirmed) {
        notes.put(EmailCodeAuthenticator.NOTE_EMAIL, EMAIL);
        notes.put(EmailCodeAuthenticator.NOTE_ATTEMPT, "a1");
        if (confirmed) notes.put(EmailCodeAuthenticator.NOTE_CONFIRMED, "true");
    }

    void submitAbout() {
        post("step", "about", "firstName", "Ada", "password", "correct horse battery");
    }

    @Test
    void aboutYouIsRefusedUntilThisSessionConfirmed() {
        startedAttempt(false);
        new SignupGuard(store, () -> store.now, "realm-1", 300).send(EMAIL, "a1", "dtu-compass", "x");
        // Even a link opened elsewhere doesn't confirm this session.
        new SignupGuard(store, () -> store.now, "realm-1", 300).consumeLink("a1");
        submitAbout();
        verify(profile, never()).create();
        verify(c, never()).success();
        verify(users, never()).removeUser(any(), any());
    }

    @Test
    void registeredAddressGetsTheAlreadyRegisteredEmailNotACode() throws Exception {
        UserModel old = existing(true);
        post("step", "email", "email", EMAIL);
        verify(mail).send(eq("tcSignupRegisteredSubject"), anyList(), eq("tc-signup-registered.ftl"), anyMap());
        verify(mail, never()).send(eq("tcSignupCodeSubject"), anyList(), anyString(), anyMap());
        verify(users, never()).removeUser(any(), any());
        verify(old, never()).setEmailVerified(true);
        assertEquals(EMAIL, notes.get(EmailCodeAuthenticator.NOTE_EMAIL)); // same page as a new address
    }

    @Test
    void registeredAddressIsNeverReplacedOrVerifiedEvenAfterConfirmation() {
        UserModel old = existing(true);
        startedAttempt(true);
        submitAbout();
        verify(users, never()).removeUser(any(), any());
        verify(profile, never()).create();
        verify(old, never()).setEmailVerified(true);
        verify(c, never()).success();
    }

    @Test
    void neverVerifiedAccountGetsACodeAndIsDeletedOnlyAfterConfirmation() throws Exception {
        UserModel old = existing(false);
        post("step", "email", "email", EMAIL);
        verify(mail).send(eq("tcSignupCodeSubject"), anyList(), eq("tc-signup-code.ftl"), anyMap());
        verify(users, never()).removeUser(any(), any());

        submitAbout(); // not confirmed yet
        verify(users, never()).removeUser(any(), any());

        notes.put(EmailCodeAuthenticator.NOTE_CONFIRMED, "true");
        submitAbout();
        var order = inOrder(users, profile, created, c);
        order.verify(users).removeUser(realm, old);
        order.verify(profile).create();
        order.verify(created).setEmailVerified(true);
        order.verify(c).success();
    }

    @Test
    void confirmedSignUpCreatesAVerifiedUserAndKeepsItToThisApp() {
        startedAttempt(true);
        submitAbout(); // allApps unticked
        verify(created).setEmailVerified(true);
        verify(created).setAttribute(EmailCodeAuthenticator.APPS_ATTRIBUTE, List.of("dtu-compass"));
        verify(created).addRequiredAction(OfferPasskeyAction.ID);
        verify(event).success();
        verify(c).newEvent();
        verify(c).success();
    }

    @Test
    void codeTypedHereConfirmsAndWrongCodesAreLogged() {
        post("step", "email", "email", EMAIL);
        post("step", "code", "code", "not-it");
        verify(event).error(Errors.INVALID_CODE);
        assertEquals(null, notes.get(EmailCodeAuthenticator.NOTE_CONFIRMED));
    }

    @Test
    void codeCannotContinueOnceTheLinkWasOpenedElsewhere() {
        post("step", "email", "email", EMAIL);
        new SignupGuard(store, () -> store.now, "realm-1", 300).consumeLink(notes.get(EmailCodeAuthenticator.NOTE_ATTEMPT));
        post("step", "code", "code", "123456");
        assertEquals(null, notes.get(EmailCodeAuthenticator.NOTE_CONFIRMED));
        post("step", "check");
        assertEquals(null, notes.get(EmailCodeAuthenticator.NOTE_CONFIRMED)); // no "I've clicked the link" any more
    }

    @Test
    void dailyCapFallsBackToTheDefaultWhenNotANumber() {
        AuthenticatorConfigModel cfg = new AuthenticatorConfigModel();
        assertEquals(300, EmailCodeAuthenticator.dailyCap(null));
        cfg.setConfig(Map.of(EmailCodeAuthenticator.CONFIG_DAILY_CAP, "lots"));
        assertEquals(300, EmailCodeAuthenticator.dailyCap(cfg));
        cfg.setConfig(Map.of(EmailCodeAuthenticator.CONFIG_DAILY_CAP, " 50 "));
        assertEquals(50, EmailCodeAuthenticator.dailyCap(cfg));
    }
}

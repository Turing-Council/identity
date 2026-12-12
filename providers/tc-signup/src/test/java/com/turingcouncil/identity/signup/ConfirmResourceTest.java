package com.turingcouncil.identity.signup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.models.TokenManager;
import org.keycloak.sessions.AuthenticationSessionModel;

class ConfirmResourceTest {

    static final String ISSUER = "https://id.example/realms/turing-council";

    final FakeStore store = new FakeStore();
    final SignupGuard guard = new SignupGuard(store, () -> store.now, "realm-1", 300);
    final KeycloakSession session = mock(KeycloakSession.class, RETURNS_DEEP_STUBS);
    final LoginFormsProvider forms = mock(LoginFormsProvider.class, RETURNS_SELF);
    final TokenManager tokens = mock(TokenManager.class);
    final RealmModel realm = mock(RealmModel.class);
    final Map<String, String> authNotes = new HashMap<>();
    final Map<String, String> clientNotes = new HashMap<>();
    String allowedRedirect = "https://compass/cb";

    /** Keycloak's auth-session manager and redirect check need a running server; the rest is real. */
    final ConfirmResource resource = new ConfirmResource(session) {
        @Override
        AuthenticationSessionModel newAuthSession(RealmModel r, ClientModel c) {
            AuthenticationSessionModel s = mock(AuthenticationSessionModel.class);
            doAnswer(i -> authNotes.put(i.getArgument(0), i.getArgument(1))).when(s).setAuthNote(anyString(), anyString());
            doAnswer(i -> clientNotes.put(i.getArgument(0), i.getArgument(1))).when(s).setClientNote(anyString(), anyString());
            when(s.getTabId()).thenReturn("tab1");
            return s;
        }

        @Override
        String verifiedRedirect(String redirectUri, ClientModel client) {
            return redirectUri != null && redirectUri.equals(allowedRedirect) ? redirectUri : null;
        }
    };

    @BeforeEach
    void setUp() {
        when(realm.getId()).thenReturn("realm-1");
        when(realm.getName()).thenReturn("turing-council");
        ClientModel client = mock(ClientModel.class);
        when(client.getClientId()).thenReturn("dtu-compass");
        when(client.isEnabled()).thenReturn(true);
        when(realm.getClientByClientId("dtu-compass")).thenReturn(client);
        when(session.getContext().getRealm()).thenReturn(realm);
        when(session.getContext().getUri().getBaseUri()).thenReturn(URI.create("https://id.example/"));
        headers("same-origin", null);
        when(session.tokens()).thenReturn(tokens);
        doReturn(store).when(session).getProvider(SingleUseObjectProvider.class);
        doReturn(forms).when(session).getProvider(LoginFormsProvider.class);
    }

    void headers(String secFetchSite, String origin) {
        when(session.getContext().getRequestHeaders().getHeaderString("Sec-Fetch-Site")).thenReturn(secFetchSite);
        when(session.getContext().getRequestHeaders().getHeaderString("Origin")).thenReturn(origin);
    }

    void decodesTo(ConfirmToken t) {
        when(tokens.decode(eq("tok"), eq(ConfirmToken.class))).thenReturn(t);
    }

    String sent(String attempt) {
        decodesTo(new ConfirmToken(ISSUER, attempt));
        return guard.send("a@dtu.dk", attempt, "dtu-compass", "https://compass/cb").code();
    }

    @Test
    void acceptsOnlyOurUnexpiredTokenForThisRealm() {
        assertEquals("tcSignupLinkInvalid", resource.reject(null));
        decodesTo(null); // bad signature
        assertEquals("tcSignupLinkInvalid", resource.reject("tok"));

        ConfirmToken other = new ConfirmToken(ISSUER, "a1");
        other.type("Bearer"); // e.g. an access token signed by the same realm
        decodesTo(other);
        assertEquals("tcSignupLinkInvalid", resource.reject("tok"));

        decodesTo(new ConfirmToken("https://id.example/realms/other", "a1"));
        assertEquals("tcSignupLinkInvalid", resource.reject("tok"));

        ConfirmToken old = new ConfirmToken(ISSUER, "a1");
        old.exp(1L);
        decodesTo(old);
        assertEquals("tcSignupLinkExpired", resource.reject("tok"));

        decodesTo(new ConfirmToken(ISSUER, "a1"));
        assertNull(resource.reject("tok"));
    }

    @Test
    void getShowsTheAddressAndNeverSpendsTheLink() {
        sent("a1");
        resource.confirmPage("tok");
        resource.confirmPage("tok"); // a mail scanner prefetching twice
        verify(forms, never()).createErrorPage(org.mockito.ArgumentMatchers.any());
        verify(forms, org.mockito.Mockito.times(2)).setAttribute("tcEmail", "a@dtu.dk");
        assertEquals(SignupGuard.Link.CONFIRMED, guard.consumeLink("a1").outcome());
    }

    @Test
    void getAfterTheSignUpFinishedSaysAlreadyUsedNotExpired() {
        sent("a1");
        guard.finish("a@dtu.dk", "a1");
        resource.confirmPage("tok");
        verify(forms).setError("tcSignupLinkUsed");
        verify(forms, never()).setAttribute(org.mockito.ArgumentMatchers.eq("tcEmail"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void postContinuesInThisBrowserAndClosesTheStartingTab() {
        String code = sent("a1");
        ConfirmResource.Next next = resource.start("tok");
        assertNull(next.error());
        assertEquals("https://id.example/realms/turing-council/login-actions/registration?client_id=dtu-compass&tab_id=tab1",
                next.location());
        assertEquals("a@dtu.dk", authNotes.get(EmailCodeAuthenticator.NOTE_EMAIL));
        assertEquals("a1", authNotes.get(EmailCodeAuthenticator.NOTE_ATTEMPT));
        assertEquals("true", authNotes.get(EmailCodeAuthenticator.NOTE_CONFIRMED));
        assertEquals("registration", authNotes.get("current.flow.path"));
        // Ends on our "account ready" page, not the app's redirect_uri (no state/PKCE in this browser).
        assertEquals("https://id.example/realms/turing-council/tc-signup/done?client_id=dtu-compass",
                clientNotes.get("redirect_uri"));
        assertEquals(SignupGuard.Check.CLOSED, guard.checkCode("a@dtu.dk", "a1", code));
        assertEquals("tcSignupLinkUsed", resource.start("tok").error());
    }

    @Test
    void crossSitePostIsRejectedAndDoesNotSpendTheLink() {
        sent("a1");
        headers("cross-site", "https://evil.example");
        assertEquals("tcSignupConfirmBlocked", resource.start("tok").error());
        headers(null, "https://evil.example"); // older browser: Origin decides
        assertEquals("tcSignupConfirmBlocked", resource.start("tok").error());
        headers(null, null);
        assertEquals("tcSignupConfirmBlocked", resource.start("tok").error());
        assertNull(authNotes.get(EmailCodeAuthenticator.NOTE_CONFIRMED));

        headers(null, "https://id.example");
        assertNull(resource.start("tok").error());
    }

    @Test
    void redirectUriNoLongerAllowedForTheClientIsRejected() {
        sent("a1");
        allowedRedirect = "https://compass/other";
        assertEquals("tcSignupLinkExpired", resource.start("tok").error());
        assertNull(authNotes.get(EmailCodeAuthenticator.NOTE_CONFIRMED));
    }

    @Test
    void usedOrClosedLinkIsRefusedWithoutStartingASession() {
        sent("a1");
        guard.finish("a@dtu.dk", "a1");
        resource.confirm("tok");
        verify(forms).setError("tcSignupLinkUsed");
        verify(forms).createErrorPage(Response.Status.BAD_REQUEST);
        assertNull(authNotes.get(EmailCodeAuthenticator.NOTE_CONFIRMED));
    }

    @Test
    void linkForAnUnknownAttemptIsRefused() {
        decodesTo(new ConfirmToken(ISSUER, "never-sent"));
        assertEquals("tcSignupLinkExpired", resource.start("tok").error());
        assertNull(authNotes.get(EmailCodeAuthenticator.NOTE_CONFIRMED));
    }
}

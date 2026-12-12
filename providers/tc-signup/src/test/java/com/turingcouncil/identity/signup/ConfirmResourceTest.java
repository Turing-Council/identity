package com.turingcouncil.identity.signup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.models.TokenManager;

class ConfirmResourceTest {

    static final String ISSUER = "https://id.example/realms/turing-council";

    final FakeStore store = new FakeStore();
    final KeycloakSession session = mock(KeycloakSession.class, RETURNS_DEEP_STUBS);
    final LoginFormsProvider forms = mock(LoginFormsProvider.class, RETURNS_SELF);
    final TokenManager tokens = mock(TokenManager.class);
    final ConfirmResource resource = new ConfirmResource(session);

    @BeforeEach
    void setUp() {
        RealmModel realm = mock(RealmModel.class);
        when(realm.getId()).thenReturn("realm-1");
        when(realm.getName()).thenReturn("turing-council");
        when(session.getContext().getRealm()).thenReturn(realm);
        when(session.getContext().getUri().getBaseUri()).thenReturn(URI.create("https://id.example/"));
        org.mockito.Mockito.doReturn(store).when(session).getProvider(SingleUseObjectProvider.class);
        when(session.tokens()).thenReturn(tokens);
        org.mockito.Mockito.doReturn(forms).when(session).getProvider(LoginFormsProvider.class);
    }

    void decodesTo(ConfirmToken t) {
        when(tokens.decode(eq("tok"), eq(ConfirmToken.class))).thenReturn(t);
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
    void getNeverSpendsTheLink() {
        decodesTo(new ConfirmToken(ISSUER, "a1"));
        resource.confirmPage("tok");
        resource.confirmPage("tok"); // a mail scanner prefetching twice
        verify(forms, never()).createErrorPage(any());
        assertEquals(SignupGuard.Link.EXPIRED, new SignupGuard(store, () -> store.now, "realm-1", 300).consumeLink("a1").outcome());
    }

    @Test
    void usedOrClosedLinkIsRefusedWithoutStartingASession() {
        decodesTo(new ConfirmToken(ISSUER, "a1"));
        SignupGuard guard = new SignupGuard(store, () -> store.now, "realm-1", 300);
        guard.send("a@dtu.dk", "a1", "dtu-compass", "https://compass/cb");
        guard.finish("a@dtu.dk", "a1");
        resource.confirm("tok");
        verify(forms).setError("tcSignupLinkUsed");
        verify(forms).createErrorPage(Response.Status.BAD_REQUEST);
        verify(session, never()).authenticationSessions();
    }

    @Test
    void linkForAnUnknownAttemptIsRefused() {
        decodesTo(new ConfirmToken(ISSUER, "never-sent"));
        resource.confirm("tok");
        verify(forms).setError("tcSignupLinkExpired");
        verify(session, never()).authenticationSessions();
    }
}

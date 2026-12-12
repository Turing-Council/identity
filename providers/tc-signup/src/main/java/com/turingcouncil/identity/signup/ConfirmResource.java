package com.turingcouncil.identity.signup;

import java.net.URI;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.keycloak.Config;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.services.ErrorPage;
import org.keycloak.services.Urls;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.services.resource.RealmResourceProvider;
import org.keycloak.services.resource.RealmResourceProviderFactory;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;

/**
 * {@code GET /realms/{realm}/tc-signup/confirm?token=...}: the link in the sign-up email
 * (ADR-002 §1 step 2). Marks the attempt confirmed; the browser that started the sign-up goes
 * straight on, any other browser is told to go back to the first window.
 */
public class ConfirmResource implements RealmResourceProvider, RealmResourceProviderFactory {

    public static final String ID = "tc-signup";

    private final KeycloakSession session;

    public ConfirmResource() {
        this(null);
    }

    ConfirmResource(KeycloakSession session) {
        this.session = session;
    }

    @GET
    @Path("confirm")
    @Produces(MediaType.TEXT_HTML)
    public Response confirm(@QueryParam("token") String token) {
        RealmModel realm = session.getContext().getRealm();
        String issuer = Urls.realmIssuer(session.getContext().getUri().getBaseUri(), realm.getName());
        ConfirmToken t = token == null ? null : session.tokens().decode(token, ConfirmToken.class);
        if (t == null || !ConfirmToken.TYPE.equals(t.getType()) || !issuer.equals(t.getIssuer())
                || t.email == null || t.attempt == null) {
            return ErrorPage.error(session, null, Response.Status.BAD_REQUEST, "tcSignupLinkInvalid");
        }
        if (!t.isActive()) {
            return ErrorPage.error(session, null, Response.Status.BAD_REQUEST, "tcSignupLinkExpired");
        }
        // The daily cap (authenticator config) only matters for sending, so no config here.
        SignupGuard guard = EmailCodeAuthenticator.guard(session, realm, null);
        switch (guard.confirmLink(t.email, t.attempt)) {
            case ALREADY_USED:
                return ErrorPage.error(session, null, Response.Status.BAD_REQUEST, "tcSignupLinkUsed");
            case EXPIRED:
                return ErrorPage.error(session, null, Response.Status.BAD_REQUEST, "tcSignupLinkExpired");
            default:
                break;
        }
        // Same browser: its auth-session cookie (path /realms/{realm}/) reaches us; continue its sign-up.
        RootAuthenticationSessionModel root = new AuthenticationSessionManager(session).getCurrentRootAuthenticationSession(realm);
        if (root != null) {
            for (AuthenticationSessionModel s : root.getAuthenticationSessions().values()) {
                String refresh = s.getAuthNote(EmailCodeAuthenticator.NOTE_REFRESH);
                if (t.attempt.equals(s.getAuthNote(EmailCodeAuthenticator.NOTE_ATTEMPT)) && refresh != null) {
                    s.setAuthNote(EmailCodeAuthenticator.NOTE_CONFIRMED, "true");
                    return Response.seeOther(URI.create(refresh)).build();
                }
            }
        }
        return session.getProvider(LoginFormsProvider.class).setInfo("tcSignupLinkConfirmed").createInfoPage();
    }

    @Override
    public Object getResource() {
        return this;
    }

    @Override
    public RealmResourceProvider create(KeycloakSession session) {
        return new ConfirmResource(session);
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

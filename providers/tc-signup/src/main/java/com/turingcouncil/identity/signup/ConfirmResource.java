package com.turingcouncil.identity.signup;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.keycloak.Config;
import org.keycloak.OAuth2Constants;
import org.keycloak.authentication.AuthenticationProcessor;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.services.ErrorPage;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.services.resource.RealmResourceProvider;
import org.keycloak.services.resource.RealmResourceProviderFactory;
import org.keycloak.services.resources.LoginActionsService;
import org.keycloak.sessions.AuthenticationSessionModel;

/**
 * The link in the sign-up email (ADR-002 §1 step 2), {@code /realms/{realm}/tc-signup/confirm}.
 * GET only shows "Continue only if it was you" (mail scanners prefetch GETs). The POST spends the
 * link and continues the sign-up in the browser that posted, in a fresh auth session for the
 * client the sign-up started from, so whoever started it elsewhere can't finish it.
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
    public Response confirmPage(@QueryParam("token") String token) {
        RealmModel realm = session.getContext().getRealm();
        String reject = reject(token);
        if (reject != null) {
            return ErrorPage.error(session, null, Response.Status.BAD_REQUEST, reject);
        }
        return session.getProvider(LoginFormsProvider.class)
                .setAttribute("tcToken", token)
                .setAttribute("tcConfirmUrl", realmUrl(session.getContext().getUri().getBaseUri(), realm, ID + "/confirm"))
                .createForm("tc-signup-confirm.ftl");
    }

    @POST
    @Path("confirm")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public Response confirm(@FormParam("token") String token) {
        RealmModel realm = session.getContext().getRealm();
        String reject = reject(token);
        if (reject != null) {
            return ErrorPage.error(session, null, Response.Status.BAD_REQUEST, reject);
        }
        String attempt = session.tokens().decode(token, ConfirmToken.class).attempt;
        // The daily cap (authenticator config) only matters for sending, so no config here.
        SignupGuard.LinkResult r = EmailCodeAuthenticator.guard(session, realm, null).consumeLink(attempt);
        if (r.outcome() == SignupGuard.Link.ALREADY_USED) {
            return ErrorPage.error(session, null, Response.Status.BAD_REQUEST, "tcSignupLinkUsed");
        }
        ClientModel client = r.clientId() == null ? null : realm.getClientByClientId(r.clientId());
        if (r.outcome() != SignupGuard.Link.CONFIRMED || client == null || !client.isEnabled() || r.redirectUri() == null) {
            return ErrorPage.error(session, null, Response.Status.BAD_REQUEST, "tcSignupLinkExpired");
        }

        // A fresh auth session in this browser, as Keycloak's ActionTokenContext.createAuthenticationSessionForClient.
        URI base = session.getContext().getUri().getBaseUri();
        AuthenticationSessionModel s = new AuthenticationSessionManager(session)
                .createAuthenticationSession(realm, true).createAuthenticationSession(client);
        s.setAction(AuthenticationSessionModel.Action.AUTHENTICATE.name());
        s.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        s.setRedirectUri(r.redirectUri());
        s.setClientNote(OIDCLoginProtocol.REDIRECT_URI_PARAM, r.redirectUri());
        s.setClientNote(OIDCLoginProtocol.RESPONSE_TYPE_PARAM, OAuth2Constants.CODE);
        s.setClientNote(OIDCLoginProtocol.ISSUER, realmUrl(base, realm, ""));
        s.setAuthNote(AuthenticationProcessor.CURRENT_FLOW_PATH, LoginActionsService.REGISTRATION_PATH);
        s.setAuthNote(EmailCodeAuthenticator.NOTE_EMAIL, r.email());
        s.setAuthNote(EmailCodeAuthenticator.NOTE_ATTEMPT, attempt);
        s.setAuthNote(EmailCodeAuthenticator.NOTE_CONFIRMED, "true");
        return Response.seeOther(URI.create(realmUrl(base, realm, "login-actions/" + LoginActionsService.REGISTRATION_PATH
                + "?client_id=" + enc(client.getClientId()) + "&tab_id=" + enc(s.getTabId())))).build();
    }

    /** Null if the token is ours, for this realm and still valid; else the message key to show. */
    String reject(String token) {
        ConfirmToken t = token == null ? null : session.tokens().decode(token, ConfirmToken.class);
        String issuer = realmUrl(session.getContext().getUri().getBaseUri(), session.getContext().getRealm(), "");
        if (t == null || !ConfirmToken.TYPE.equals(t.getType()) || !issuer.equals(t.getIssuer()) || t.attempt == null) {
            return "tcSignupLinkInvalid";
        }
        return t.isActive() ? null : "tcSignupLinkExpired";
    }

    /** {@code <base>realms/<realm>[/path]}; the same string as Keycloak's issuer when path is empty. */
    static String realmUrl(URI base, RealmModel realm, String path) {
        String b = base.toString().endsWith("/") ? base.toString() : base + "/";
        return b + "realms/" + enc(realm.getName()) + (path.isEmpty() ? "" : "/" + path);
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20");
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

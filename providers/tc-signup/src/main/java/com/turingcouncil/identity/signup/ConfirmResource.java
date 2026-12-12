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
import jakarta.ws.rs.core.HttpHeaders;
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
import org.keycloak.protocol.oidc.utils.RedirectUtils;
import org.keycloak.services.ErrorPage;
import org.keycloak.services.managers.AuthenticationSessionManager;
import org.keycloak.services.resource.RealmResourceProvider;
import org.keycloak.services.resource.RealmResourceProviderFactory;
import org.keycloak.services.resources.LoginActionsService;
import org.keycloak.services.util.ResolveRelative;
import org.keycloak.sessions.AuthenticationSessionModel;

/**
 * The link in the sign-up email (ADR-002 §1 step 2), {@code /realms/{realm}/tc-signup/confirm}.
 * GET only shows "Continue only if it was you" with the address (mail scanners prefetch GETs).
 * The POST, accepted only from our own page, spends the link and continues the sign-up in the
 * browser that posted, in a fresh auth session for the client the sign-up started from, so
 * whoever started it elsewhere can't finish it. That session ends on {@code /done}.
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
        String email = null;
        if (reject == null) {
            String attempt = session.tokens().decode(token, ConfirmToken.class).attempt;
            // Spent (by this link, the code, or a finished sign-up) wins over "gone": the attempt is dropped on finish.
            reject = guard(realm).linkUsed(attempt) ? "tcSignupLinkUsed" : null;
            email = reject != null ? null : guard(realm).emailOf(attempt);
        }
        if (reject != null || email == null) {
            return ErrorPage.error(session, null, Response.Status.BAD_REQUEST, reject != null ? reject : "tcSignupLinkExpired");
        }
        return session.getProvider(LoginFormsProvider.class)
                .setAttribute("tcToken", token)
                .setAttribute("tcEmail", email)
                .setAttribute("tcConfirmUrl", realmUrl(session.getContext().getUri().getBaseUri(), realm, ID + "/confirm"))
                .createForm("tc-signup-confirm.ftl");
    }

    @POST
    @Path("confirm")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public Response confirm(@FormParam("token") String token) {
        Next next = start(token);
        return next.error() != null
                ? ErrorPage.error(session, null, Response.Status.BAD_REQUEST, next.error())
                : Response.seeOther(URI.create(next.location())).build();
    }

    /** Where the link's POST goes: an error key, or the URL that shows "About you" in this browser. */
    record Next(String error, String location) {}

    Next start(String token) {
        RealmModel realm = session.getContext().getRealm();
        URI base = session.getContext().getUri().getBaseUri();
        if (!sameOrigin(base)) {
            return new Next("tcSignupConfirmBlocked", null); // login CSRF: another site posting its own token
        }
        String reject = reject(token);
        if (reject != null) {
            return new Next(reject, null);
        }
        String attempt = session.tokens().decode(token, ConfirmToken.class).attempt;
        SignupGuard.LinkResult r = guard(realm).consumeLink(attempt);
        if (r.outcome() == SignupGuard.Link.ALREADY_USED) {
            return new Next("tcSignupLinkUsed", null);
        }
        ClientModel client = r.clientId() == null ? null : realm.getClientByClientId(r.clientId());
        if (r.outcome() != SignupGuard.Link.CONFIRMED || client == null || !client.isEnabled()
                || verifiedRedirect(r.redirectUri(), client) == null) {
            return new Next("tcSignupLinkExpired", null);
        }

        // A fresh auth session in this browser, as Keycloak's ActionTokenContext.createAuthenticationSessionForClient.
        // It ends at our /done page, not the app: the app's state, nonce and PKCE live in the other browser.
        String done = realmUrl(base, realm, ID + "/done?client_id=" + enc(client.getClientId()));
        AuthenticationSessionModel s = newAuthSession(realm, client);
        s.setAction(AuthenticationSessionModel.Action.AUTHENTICATE.name());
        s.setProtocol(OIDCLoginProtocol.LOGIN_PROTOCOL);
        s.setRedirectUri(done);
        s.setClientNote(OIDCLoginProtocol.REDIRECT_URI_PARAM, done);
        s.setClientNote(OIDCLoginProtocol.RESPONSE_TYPE_PARAM, OAuth2Constants.CODE);
        s.setClientNote(OIDCLoginProtocol.ISSUER, realmUrl(base, realm, ""));
        s.setAuthNote(AuthenticationProcessor.CURRENT_FLOW_PATH, LoginActionsService.REGISTRATION_PATH);
        s.setAuthNote(EmailCodeAuthenticator.NOTE_EMAIL, r.email());
        s.setAuthNote(EmailCodeAuthenticator.NOTE_ATTEMPT, attempt);
        s.setAuthNote(EmailCodeAuthenticator.NOTE_CONFIRMED, "true");
        return new Next(null, realmUrl(base, realm, "login-actions/" + LoginActionsService.REGISTRATION_PATH
                + "?client_id=" + enc(client.getClientId()) + "&tab_id=" + enc(s.getTabId())));
    }

    /**
     * End of a sign-up started by the link: Keycloak has set the SSO cookie, and the authorization
     * code it appends here is ignored (expires unused). "Your account is ready" links to the app,
     * whose own sign-in then passes silently through SSO.
     */
    @GET
    @Path("done")
    @Produces(MediaType.TEXT_HTML)
    public Response done(@QueryParam("client_id") String clientId) {
        RealmModel realm = session.getContext().getRealm();
        ClientModel client = clientId == null ? null : realm.getClientByClientId(clientId);
        String target = client == null ? null : client.getBaseUrl() != null
                ? ResolveRelative.resolveRelativeUri(session, client.getRootUrl(), client.getBaseUrl())
                : client.getRootUrl();
        if (target == null || target.isBlank()) {
            target = realmUrl(session.getContext().getUri().getBaseUri(), realm, "account");
        }
        return session.getProvider(LoginFormsProvider.class)
                .setResponseHeader("Referrer-Policy", "no-referrer") // keep the unused code out of Referer
                .setSuccess("tcSignupAccountReady")
                .setAttribute("pageRedirectUri", target)
                .createInfoPage();
    }

    /** Sec-Fetch-Site must be same-origin; without it (older browsers), Origin must be ours. */
    boolean sameOrigin(URI base) {
        HttpHeaders h = session.getContext().getRequestHeaders();
        String site = h.getHeaderString("Sec-Fetch-Site");
        if (site != null) {
            return "same-origin".equals(site);
        }
        String origin = h.getHeaderString("Origin");
        return origin != null && origin.equals(base.getScheme() + "://" + base.getRawAuthority());
    }

    /** Seams for the tests; Keycloak's own code in production. */
    AuthenticationSessionModel newAuthSession(RealmModel realm, ClientModel client) {
        return new AuthenticationSessionManager(session).createAuthenticationSession(realm, true).createAuthenticationSession(client);
    }

    String verifiedRedirect(String redirectUri, ClientModel client) {
        return redirectUri == null ? null : RedirectUtils.verifyRedirectUri(session, redirectUri, client);
    }

    private SignupGuard guard(RealmModel realm) {
        // The daily cap (authenticator config) only matters for sending, so no config here.
        return EmailCodeAuthenticator.guard(session, realm, null);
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

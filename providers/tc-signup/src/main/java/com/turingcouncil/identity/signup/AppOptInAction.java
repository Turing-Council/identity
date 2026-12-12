package com.turingcouncil.identity.signup;

import java.util.ArrayList;
import java.util.List;

import org.keycloak.Config;
import org.keycloak.authentication.RequiredActionContext;
import org.keycloak.authentication.RequiredActionFactory;
import org.keycloak.authentication.RequiredActionProvider;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;

/**
 * ADR-002 §4: a student who kept their account to some apps ({@code tc.apps} set) is asked
 * "Use your Turing Council account in {app}?" the first time they sign in to another one.
 * No attribute means all apps. Yes adds the client; No returns error=access_denied to the client.
 * Only clients with attribute {@code tc.council-app = true} ask; account console and agent
 * clients (DCR/CIMD) never do, so "No" can't lock anyone out of changing the choice.
 */
public class AppOptInAction implements RequiredActionProvider, RequiredActionFactory {

    public static final String ID = "tc-app-opt-in";
    public static final String COUNCIL_APP_ATTRIBUTE = "tc.council-app";

    /** Pure so it can be tested: ask only when the list exists and lacks this client. */
    static boolean mustAsk(List<String> apps, String clientId) {
        return !apps.isEmpty() && !apps.contains(clientId);
    }

    @Override
    public void evaluateTriggers(RequiredActionContext c) {
        ClientModel client = c.getAuthenticationSession().getClient();
        if (!"true".equals(client.getAttribute(COUNCIL_APP_ATTRIBUTE))) {
            return;
        }
        List<String> apps = c.getUser().getAttributeStream(EmailCodeAuthenticator.APPS_ATTRIBUTE).toList();
        if (mustAsk(apps, client.getClientId())) {
            // Per sign-in, not stored on the user: the answer is what's stored.
            c.getAuthenticationSession().addRequiredAction(ID);
        }
    }

    @Override
    public void requiredActionChallenge(RequiredActionContext c) {
        c.challenge(c.form().setAttribute("tcAppName", appName(c.getAuthenticationSession().getClient()))
                .createForm("tc-app-opt-in.ftl"));
    }

    @Override
    public void processAction(RequiredActionContext c) {
        String clientId = c.getAuthenticationSession().getClient().getClientId();
        if (!"yes".equals(c.getHttpRequest().getDecodedFormParameters().getFirst("answer"))) {
            c.failure(); // Keycloak answers the client with error=access_denied
            return;
        }
        List<String> apps = new ArrayList<>(c.getUser().getAttributeStream(EmailCodeAuthenticator.APPS_ATTRIBUTE).toList());
        if (!apps.isEmpty() && !apps.contains(clientId)) {
            apps.add(clientId);
            c.getUser().setAttribute(EmailCodeAuthenticator.APPS_ATTRIBUTE, apps);
        }
        c.success();
    }

    static String appName(ClientModel client) {
        String name = client.getName();
        // "${key}" names are theme message keys; the client id reads better than the raw key.
        return name == null || name.isBlank() || name.startsWith("${") ? client.getClientId() : name;
    }

    @Override
    public String getDisplayText() {
        return "TC: use account in this app";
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

package com.turingcouncil.identity.signup;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.keycloak.authentication.RequiredActionContext;

class AppOptInActionTest {

    @Test
    void noAttributeMeansAllApps() {
        assertFalse(AppOptInAction.mustAsk(List.of(), "dtu-compass"));
    }

    @Test
    void asksOnlyForAppsNotInTheList() {
        assertFalse(AppOptInAction.mustAsk(List.of("dtu-compass"), "dtu-compass"));
        assertTrue(AppOptInAction.mustAsk(List.of("dtu-compass"), "turing-study"));
    }

    private static RequiredActionContext signIn(String clientId, String councilApp) {
        RequiredActionContext c = mock(RequiredActionContext.class, RETURNS_DEEP_STUBS);
        when(c.getAuthenticationSession().getClient().getClientId()).thenReturn(clientId);
        when(c.getAuthenticationSession().getClient().getAttribute(AppOptInAction.COUNCIL_APP_ATTRIBUTE)).thenReturn(councilApp);
        when(c.getUser().getAttributeStream(EmailCodeAuthenticator.APPS_ATTRIBUTE)).thenAnswer(i -> Stream.of("dtu-compass"));
        return c;
    }

    @Test
    void skipsClientsThatAreNotCouncilApps() {
        for (String client : List.of("account-console", "chatgpt-dcr-client")) {
            RequiredActionContext c = signIn(client, null);
            new AppOptInAction().evaluateTriggers(c);
            verify(c.getAuthenticationSession(), never()).addRequiredAction(anyString());
        }
    }

    @Test
    void asksInACouncilAppTheStudentKeptTheAccountOutOf() {
        RequiredActionContext c = signIn("turing-study", "true");
        new AppOptInAction().evaluateTriggers(c);
        verify(c.getAuthenticationSession()).addRequiredAction(AppOptInAction.ID);
    }
}

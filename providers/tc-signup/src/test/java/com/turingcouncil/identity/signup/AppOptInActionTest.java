package com.turingcouncil.identity.signup;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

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
}

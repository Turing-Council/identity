package com.turingcouncil.identity.signup;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.ws.rs.core.MultivaluedMap;
import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.common.util.Time;
import org.keycloak.email.EmailException;
import org.keycloak.email.EmailTemplateProvider;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventType;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.models.UserCredentialModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.FormMessage;
import org.keycloak.policy.PasswordPolicyManagerProvider;
import org.keycloak.policy.PolicyError;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.storage.adapter.InMemoryUserAdapter;
import org.keycloak.userprofile.UserProfileContext;
import org.keycloak.userprofile.UserProfileProvider;
import org.keycloak.userprofile.ValidationException;

/**
 * Email-first registration (ADR-002 §1, "Create account" steps 1-3) as one authenticator for the
 * realm's registration flow. The form field {@code step} says which button was pressed; see the
 * README for every page and field. No user exists until "About you" is submitted, and "About you"
 * only opens in an auth session that proved the address: by the code typed here, or by the
 * confirm link's POST, which starts its own session in the browser that opened the link.
 */
public class EmailCodeAuthenticator implements Authenticator, AuthenticatorFactory {

    public static final String ID = "tc-signup-email-code";
    public static final String CONFIG_DAILY_CAP = "dailyCap";
    public static final String APPS_ATTRIBUTE = "tc.apps";

    static final String NOTE_EMAIL = "tc.signup.email";
    static final String NOTE_ATTEMPT = "tc.signup.attempt";
    static final String NOTE_CONFIRMED = "tc.signup.confirmed";
    private static final String NOTE_WAIT = "tc.signup.wait";

    private static final Logger LOG = Logger.getLogger(EmailCodeAuthenticator.class);
    /** Duplicate errors would tell the Email step whether an account exists (ADR-002 §1). */
    private static final Set<String> EXISTS_ERRORS = Set.of("emailExistsMessage", "usernameExistsMessage");

    // ---- Authenticator ----

    @Override
    public void authenticate(AuthenticationFlowContext c) {
        AuthenticationSessionModel s = c.getAuthenticationSession();
        String email = s.getAuthNote(NOTE_EMAIL);
        if (email == null || s.getAuthNote(NOTE_ATTEMPT) == null) {
            emailPage(c, null, List.of());
        } else if (confirmed(c)) {
            aboutPage(c, Map.of(), List.of());
        } else {
            codePage(c, email, List.of());
        }
    }

    @Override
    public void action(AuthenticationFlowContext c) {
        MultivaluedMap<String, String> form = c.getHttpRequest().getDecodedFormParameters();
        AuthenticationSessionModel s = c.getAuthenticationSession();
        String email = s.getAuthNote(NOTE_EMAIL);
        String attempt = s.getAuthNote(NOTE_ATTEMPT);
        String step = form.getFirst("step");

        if ("email".equals(step) || email == null || attempt == null) {
            submitEmail(c, SignupGuard.normalize(form.getFirst("email")));
            return;
        }
        switch (step == null ? "" : step) {
            case "change" -> {
                s.removeAuthNote(NOTE_EMAIL);
                s.removeAuthNote(NOTE_ATTEMPT);
                s.removeAuthNote(NOTE_CONFIRMED);
                emailPage(c, email, List.of());
            }
            case "resend" -> {
                String error = sendEmail(c, email, attempt);
                codePage(c, email, error == null ? List.of() : List.of(new FormMessage(error, waitArg(c))));
            }
            case "code" -> {
                SignupGuard.Check r = guard(c).checkCode(email, attempt, form.getFirst("code"));
                if (r == SignupGuard.Check.OK) {
                    s.setAuthNote(NOTE_CONFIRMED, "true");
                    aboutPage(c, Map.of(), List.of());
                    return;
                }
                // Wrong codes show up in the events log, so brute force is visible.
                c.getEvent().clone().detail(Details.EMAIL, email).detail("tc_signup", r.name().toLowerCase())
                        .error(Errors.INVALID_CODE);
                String key = switch (r) {
                    case TOO_MANY -> "tcSignupCodeTooMany";
                    case EXPIRED -> "tcSignupCodeExpired";
                    case CLOSED -> "tcSignupFinishElsewhere";
                    default -> "tcSignupCodeWrong";
                };
                codePage(c, email, List.of(new FormMessage("code", key)));
            }
            case "about" -> submitAbout(c, form, email, attempt);
            default -> authenticate(c);
        }
    }

    private void submitEmail(AuthenticationFlowContext c, String email) {
        AuthenticationSessionModel s = c.getAuthenticationSession();
        List<FormMessage> errors = profileErrors(c, Map.of("email", email == null ? "" : email,
                "username", email == null ? "" : email), Set.of("email", "username"));
        if (!errors.isEmpty()) {
            emailPage(c, email, errors.subList(0, 1));
            return;
        }
        // Same address again in this browser keeps the attempt, so an earlier email still works.
        String attempt = email.equals(s.getAuthNote(NOTE_EMAIL)) && s.getAuthNote(NOTE_ATTEMPT) != null
                ? s.getAuthNote(NOTE_ATTEMPT) : UUID.randomUUID().toString();
        String error = sendEmail(c, email, attempt);
        if (error != null) {
            emailPage(c, email, List.of(new FormMessage("email", error, waitArg(c))));
            return;
        }
        s.setAuthNote(NOTE_EMAIL, email);
        s.setAuthNote(NOTE_ATTEMPT, attempt);
        s.removeAuthNote(NOTE_CONFIRMED);
        codePage(c, email, List.of());
    }

    /** Sends the code + link email, or "you already have an account". Returns an error key or null. */
    private String sendEmail(AuthenticationFlowContext c, String email, String attempt) {
        AuthenticationSessionModel s = c.getAuthenticationSession();
        SignupGuard guard = guard(c);
        SignupGuard.SendResult r = guard.send(email, attempt, s.getClient().getClientId(), s.getRedirectUri());
        if (r.outcome() != SignupGuard.Send.SENT) {
            c.getEvent().clone().detail(Details.EMAIL, email).detail("tc_signup", r.outcome().name().toLowerCase())
                    .error("tc_signup_limit");
        }
        switch (r.outcome()) {
            case CLOSED -> {
                return "tcSignupFinishElsewhere";
            }
            case COOLDOWN -> {
                s.setAuthNote(NOTE_WAIT, Long.toString(r.waitSeconds()));
                return "tcSignupResendWait";
            }
            case ADDRESS_CAP -> {
                s.setAuthNote(NOTE_WAIT, Long.toString((r.waitSeconds() + 59) / 60));
                return "tcSignupTooManyEmails";
            }
            case DAILY_CAP -> {
                if (guard.firstDailyCapHit()) {
                    // Alert: the admins' log alerting picks up this line (ADR-002 "Codes and limits").
                    LOG.errorf("TC-SIGNUP-DAILY-CAP realm=%s: daily sign-up email cap reached, sign-up paused until UTC midnight",
                            c.getRealm().getName());
                }
                return "tcSignupBusy";
            }
            default -> { }
        }

        KeycloakSession session = c.getSession();
        RealmModel realm = c.getRealm();
        UserModel existing = session.users().getUserByEmail(realm, email);
        boolean registered = state(session, realm, existing) == AccountState.REGISTERED;
        UserModel recipient = registered ? existing : new InMemoryUserAdapter(session, realm, "tc-signup-" + attempt);
        if (!registered) {
            recipient.setEmail(email);
        }
        URI base = session.getContext().getUri().getBaseUri();
        Map<String, Object> attrs = new HashMap<>();
        attrs.put("codeMinutes", SignupGuard.CODE_TTL / 60);
        attrs.put("linkMinutes", SignupGuard.LINK_TTL / 60);
        try {
            EmailTemplateProvider sender = session.getProvider(EmailTemplateProvider.class)
                    .setRealm(realm).setAuthenticationSession(s).setUser(recipient);
            if (registered) {
                attrs.put("signInLink", ConfirmResource.realmUrl(base, realm, "account"));
                sender.send("tcSignupRegisteredSubject", List.of(), "tc-signup-registered.ftl", attrs);
            } else {
                String token = session.tokens().encode(new ConfirmToken(ConfirmResource.realmUrl(base, realm, ""), attempt));
                attrs.put("code", r.code());
                attrs.put("link", ConfirmResource.realmUrl(base, realm, ConfirmResource.ID + "/confirm?token=" + token));
                sender.send("tcSignupCodeSubject", List.of(r.code()), "tc-signup-code.ftl", attrs);
            }
        } catch (EmailException e) {
            LOG.warnf(e, "Could not send the sign-up email in realm %s", realm.getName());
            return "emailSendErrorMessage";
        }
        return null;
    }

    private void submitAbout(AuthenticationFlowContext c, MultivaluedMap<String, String> form, String email, String attempt) {
        if (!confirmed(c)) {
            codePage(c, email, List.of(new FormMessage("code", "tcSignupNotConfirmedYet")));
            return;
        }
        KeycloakSession session = c.getSession();
        RealmModel realm = c.getRealm();
        String firstName = trim(form.getFirst("firstName"));
        String lastName = trim(form.getFirst("lastName"));
        String password = form.getFirst("password");
        boolean allApps = form.containsKey("allApps");

        Map<String, String> attrs = new HashMap<>();
        attrs.put("email", email);
        attrs.put("username", email);
        attrs.put("firstName", firstName);
        attrs.put("lastName", lastName);
        List<FormMessage> errors = new ArrayList<>(profileErrors(c, attrs, null));
        if (password == null || password.isEmpty()) {
            errors.add(new FormMessage("password", "missingPasswordMessage"));
        } else {
            PolicyError p = session.getProvider(PasswordPolicyManagerProvider.class).validate(email, password);
            if (p != null) {
                errors.add(new FormMessage("password", p.getMessage(), p.getParameters()));
            }
        }
        Map<String, String> echo = Map.of("firstName", firstName, "lastName", lastName, "allApps", Boolean.toString(allApps));
        if (!errors.isEmpty()) {
            aboutPage(c, echo, errors);
            return;
        }

        UserModel existing = session.users().getUserByEmail(realm, email);
        switch (state(session, realm, existing)) {
            case REGISTERED -> {
                // They proved the address, so saying it exists reveals nothing to a stranger.
                aboutPage(c, echo, List.of(new FormMessage("tcSignupAlreadyRegistered")));
                return;
            }
            case REPLACEABLE -> {
                LOG.infof("Replacing never-verified account %s in realm %s with a new sign-up", existing.getId(), realm.getName());
                session.users().removeUser(realm, existing);
            }
            default -> { }
        }

        UserModel user;
        try {
            user = session.getProvider(UserProfileProvider.class).create(UserProfileContext.REGISTRATION, attrs).create();
        } catch (ValidationException e) {
            aboutPage(c, echo, toMessages(e, null));
            return;
        }
        user.setEnabled(true);
        user.setEmailVerified(true);
        user.credentialManager().updateCredential(UserCredentialModel.password(password, false));
        AuthenticationSessionModel s = c.getAuthenticationSession();
        if (!allApps) {
            user.setAttribute(APPS_ATTRIBUTE, List.of(s.getClient().getClientId()));
        }
        user.addRequiredAction(OfferPasskeyAction.ID);
        guard(c).finish(email, attempt);

        // Events as Keycloak's RegistrationUserCreation: REGISTER, then a LOGIN event for the client.
        c.setUser(user);
        c.getEvent().user(user).detail(Details.USERNAME, user.getUsername()).detail(Details.EMAIL, email)
                .detail(Details.REGISTER_METHOD, "tc-signup").success();
        c.newEvent().event(EventType.LOGIN);
        c.getEvent().client(s.getClient().getClientId())
                .detail(Details.REDIRECT_URI, s.getRedirectUri())
                .detail(Details.AUTH_METHOD, s.getProtocol());
        String authType = s.getAuthNote(Details.AUTH_TYPE);
        if (authType != null) {
            c.getEvent().detail(Details.AUTH_TYPE, authType);
        }
        c.success();
    }

    // ---- helpers ----

    static AccountState state(KeycloakSession session, RealmModel realm, UserModel user) {
        if (user == null) return AccountState.NONE;
        boolean canSignIn = user.credentialManager().getStoredCredentialsStream().findAny().isPresent()
                || session.users().getFederatedIdentitiesStream(realm, user).findAny().isPresent();
        return AccountState.of(true, user.isEmailVerified(), canSignIn);
    }

    /** Only this auth session counts: a code typed here, or the link's POST that created it. */
    private static boolean confirmed(AuthenticationFlowContext c) {
        return "true".equals(c.getAuthenticationSession().getAuthNote(NOTE_CONFIRMED));
    }

    /** Runs the realm user profile (DTU email pattern etc.); keeps errors of {@code only} attributes, never "exists". */
    private static List<FormMessage> profileErrors(AuthenticationFlowContext c, Map<String, String> attrs, Set<String> only) {
        try {
            c.getSession().getProvider(UserProfileProvider.class).create(UserProfileContext.REGISTRATION, attrs).validate();
            return List.of();
        } catch (ValidationException e) {
            return toMessages(e, only);
        }
    }

    private static List<FormMessage> toMessages(ValidationException e, Set<String> only) {
        return e.getErrors().stream()
                .filter(err -> only == null || only.contains(err.getAttribute()))
                .filter(err -> !EXISTS_ERRORS.contains(err.getMessage()))
                // The username is the email here, so its errors belong to the email field.
                .map(err -> new FormMessage("username".equals(err.getAttribute()) ? "email" : err.getAttribute(),
                        err.getMessage(), err.getMessageParameters()))
                .toList();
    }

    private static Object waitArg(AuthenticationFlowContext c) {
        String w = c.getAuthenticationSession().getAuthNote(NOTE_WAIT);
        return w == null ? "" : w;
    }

    private static String trim(String v) {
        return v == null ? "" : v.trim();
    }

    static int dailyCap(AuthenticatorConfigModel config) {
        String v = config == null || config.getConfig() == null ? null : config.getConfig().get(CONFIG_DAILY_CAP);
        if (v == null || v.isBlank()) return SignupGuard.DEFAULT_DAILY_CAP;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            LOG.warnf("tc-signup: dailyCap '%s' is not a number, using %d", v, SignupGuard.DEFAULT_DAILY_CAP);
            return SignupGuard.DEFAULT_DAILY_CAP;
        }
    }

    static SignupGuard guard(KeycloakSession session, RealmModel realm, AuthenticatorConfigModel config) {
        return new SignupGuard(session.getProvider(SingleUseObjectProvider.class), Time::currentTimeSeconds,
                realm.getId(), dailyCap(config));
    }

    private static SignupGuard guard(AuthenticationFlowContext c) {
        return guard(c.getSession(), c.getRealm(), c.getAuthenticatorConfig());
    }

    private static void emailPage(AuthenticationFlowContext c, String email, List<FormMessage> errors) {
        c.challenge(withErrors(c, errors).setAttribute("tcEmail", email == null ? "" : email).createForm("tc-signup-email.ftl"));
    }

    private static void codePage(AuthenticationFlowContext c, String email, List<FormMessage> errors) {
        c.challenge(withErrors(c, errors).setAttribute("tcEmail", email).createForm("tc-signup-code.ftl"));
    }

    private static void aboutPage(AuthenticationFlowContext c, Map<String, String> echo, List<FormMessage> errors) {
        c.challenge(withErrors(c, errors)
                .setAttribute("tcEmail", c.getAuthenticationSession().getAuthNote(NOTE_EMAIL))
                .setAttribute("tcFirstName", echo.getOrDefault("firstName", ""))
                .setAttribute("tcLastName", echo.getOrDefault("lastName", ""))
                .setAttribute("tcAllApps", !"false".equals(echo.get("allApps")))
                .createForm("tc-signup-about.ftl"));
    }

    private static org.keycloak.forms.login.LoginFormsProvider withErrors(AuthenticationFlowContext c, List<FormMessage> errors) {
        return errors.isEmpty() ? c.form() : c.form().setErrors(errors);
    }

    @Override
    public boolean requiresUser() {
        return false;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return true;
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {
    }

    @Override
    public void close() {
    }

    // ---- AuthenticatorFactory ----

    @Override
    public Authenticator create(KeycloakSession session) {
        return this;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getDisplayType() {
        return "TC: email-code sign-up";
    }

    @Override
    public String getHelpText() {
        return "Email first, then a 6-digit code or link, then name and password (ADR-002). Use alone in the registration flow.";
    }

    @Override
    public String getReferenceCategory() {
        return null;
    }

    @Override
    public boolean isConfigurable() {
        return true;
    }

    @Override
    public AuthenticationExecutionModel.Requirement[] getRequirementChoices() {
        return new AuthenticationExecutionModel.Requirement[] {AuthenticationExecutionModel.Requirement.REQUIRED};
    }

    @Override
    public boolean isUserSetupAllowed() {
        return false;
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        ProviderConfigProperty cap = new ProviderConfigProperty(CONFIG_DAILY_CAP, "Daily email cap",
                "Sign-up emails per realm per UTC day; above it sign-up shows \"busy\".",
                ProviderConfigProperty.STRING_TYPE, Integer.toString(SignupGuard.DEFAULT_DAILY_CAP));
        return List.of(cap);
    }

    @Override
    public void init(Config.Scope config) {
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
    }
}

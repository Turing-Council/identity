import { i18nBuilder } from "keycloakify/login";
import type { ThemeName } from "../kc.gen";

// Ported from the old CSS-only theme's messages_*.properties: sentence case (brand book), and the
// email label says only DTU addresses work (the realm's user profile rejects others).
// The tc* keys are the copy of the sign-up pages (ADR-002, pages/Signup.tsx), the same text as the
// provider's FreeMarker fallbacks (providers/tc-signup/.../messages). Errors come resolved from
// Keycloak, so only page copy is here.
// Literals only: keycloakify reads this argument statically at build time.
const { useI18n, ofTypeI18n } = i18nBuilder
    .withThemeName<ThemeName>()
    .withCustomTranslations({
        en: {
            email: "DTU email",
            doLogIn: "Sign in",
            doForgotPassword: "Forgot password?",
            backToLogin: "« Back to sign in",
            noAccount: "New here?",
            doRegister: "Create account",
            "identity-provider-login-label": "Quickest for DTU students",
            tcOrUseEmail: "or use your email",
            tcSignupUseMicrosoft: "DTU student? Sign in with Microsoft instead, no email code needed",
            tcSignupEmailTitle: "Create your Turing Council account",
            tcSignupEmailLabel: "DTU email",
            tcSignupHaveAccount: "Already have an account? Sign in",
            tcSignupCodeTitle: "Check your email",
            tcSignupCodeSent: "We sent a 6-digit code and a link to {0}.",
            tcSignupCodeLabel: "Code",
            tcSignupResend: "Resend code",
            tcSignupChangeEmail: "Wrong email? Change it",
            tcSignupSpamHint:
                "No email? Look in your Junk or spam folder: our mail often lands there for now. Or resend the code after a minute. The link in the email continues sign-up in the browser you open it in.",
            tcSignupAboutTitle: "About you",
            tcSignupOptional: "(optional)",
            tcSignupShowPassword: "Show password",
            tcSignupPasswordHint: "12 to 128 characters, not your email.",
            tcSignupAllApps: "Use my account in all Turing Council apps",
            tcSignupCreate: "Create account",
            tcSignupConfirmTitle: "Confirm your email",
            tcSignupConfirmText: "Someone started creating a Turing Council account for {0}. Continue only if it was you.",
            tcAppOptInTitle: "Use your Turing Council account in {0}?",
            tcAppOptInText: "You chose to use your account only in some council apps. You can change this later in your account settings.",
            tcAppOptInYes: "Yes, use it here",
            tcAppOptInNo: "No",
            tcPasskeyTitle: "Add a passkey?",
            tcPasskeyText: "Sign in with your fingerprint or face next time.",
            tcPasskeyAdd: "Add passkey",
            tcPasskeyLater: "Not now",
            tcPasskeySkip: "Not now: sign in with your password instead"
        },
        // Partial on purpose: the other keys fall back to English or Keycloakify's own messages.
        // @ts-expect-error the builder's type wants every key in every language
        da: {
            email: "DTU-email",
            noAccount: "Ny her?",
            doRegister: "Opret konto",
            "identity-provider-login-label": "Hurtigst for DTU-studerende",
            tcOrUseEmail: "eller brug din mail",
            tcSignupUseMicrosoft: "DTU-studerende? Log ind med Microsoft i stedet, uden kode på mail",
            tcSignupEmailTitle: "Opret din Turing Council-konto",
            tcSignupEmailLabel: "DTU-mail",
            tcSignupHaveAccount: "Har du allerede en konto? Log ind",
            tcSignupCodeTitle: "Tjek din mail",
            tcSignupCodeSent: "Vi har sendt en 6-cifret kode og et link til {0}.",
            tcSignupCodeLabel: "Kode",
            tcSignupResend: "Send koden igen",
            tcSignupChangeEmail: "Forkert mail? Skift den",
            tcSignupSpamHint:
                "Ingen mail? Kig i din uønsket mail- eller spammappe: vores mails havner der tit lige nu. Eller send koden igen efter et minut. Linket i mailen fortsætter oprettelsen i den browser, du åbner det i.",
            tcSignupAboutTitle: "Om dig",
            tcSignupOptional: "(valgfrit)",
            tcSignupShowPassword: "Vis adgangskode",
            tcSignupPasswordHint: "12 til 128 tegn, ikke din mail.",
            tcSignupAllApps: "Brug min konto i alle Turing Council-apps",
            tcSignupCreate: "Opret konto",
            tcSignupConfirmTitle: "Bekræft din mail",
            tcSignupConfirmText: "Nogen er begyndt at oprette en Turing Council-konto til {0}. Fortsæt kun, hvis det var dig.",
            tcAppOptInTitle: "Brug din Turing Council-konto i {0}?",
            tcAppOptInText: "Du valgte kun at bruge din konto i nogle af rådets apps. Du kan ændre det senere i dine kontoindstillinger.",
            tcAppOptInYes: "Ja, brug den her",
            tcAppOptInNo: "Nej",
            tcPasskeyTitle: "Tilføj en adgangsnøgle?",
            tcPasskeyText: "Log ind med dit fingeraftryk eller ansigt næste gang.",
            tcPasskeyAdd: "Tilføj adgangsnøgle",
            tcPasskeyLater: "Ikke nu",
            tcPasskeySkip: "Ikke nu: log ind med din adgangskode i stedet"
        },
        // @ts-expect-error as above
        de: { email: "DTU-E-Mail" }
    })
    .build();

type I18n = typeof ofTypeI18n;

export { useI18n, type I18n };

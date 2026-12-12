import { i18nBuilder } from "keycloakify/login";
import type { ThemeName } from "../kc.gen";

// Ported from the old CSS-only theme's messages_*.properties: sentence case (brand book), and the
// email label says only DTU addresses work (the realm's user profile rejects others).
// Literals only: keycloakify reads this argument statically at build time.
const { useI18n, ofTypeI18n } = i18nBuilder
    .withThemeName<ThemeName>()
    .withCustomTranslations({
        en: {
            email: "DTU email",
            doLogIn: "Sign in",
            doForgotPassword: "Forgot password?",
            backToLogin: "« Back to sign in"
        },
        // Partial on purpose: the other keys fall back to Keycloakify's own Danish/German messages.
        // @ts-expect-error the builder's type wants every key in every language
        da: { email: "DTU-email" },
        // @ts-expect-error as above
        de: { email: "DTU-E-Mail" }
    })
    .build();

type I18n = typeof ofTypeI18n;

export { useI18n, type I18n };

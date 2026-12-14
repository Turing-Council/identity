import { Suspense, lazy } from "react";
import type { KcContext } from "./KcContext";
import { useI18n, type I18n } from "./i18n";
import DefaultPage from "keycloakify/login/DefaultPage";
import Template from "keycloakify/login/Template";
import type { TemplateProps } from "keycloakify/login/TemplateProps";
import Signup, { isTcPage } from "./pages/Signup";
import "./turing-council.css";
const UserProfileFormFields = lazy(() => import("keycloakify/login/UserProfileFormFields"));

// Keycloakify's default pages, restyled, plus the sign-up provider's pages (ADR-002).
export default function KcPage(props: { kcContext: KcContext }) {
    const { kcContext } = props;
    const { i18n } = useI18n({ kcContext });

    if (isTcPage(kcContext)) {
        return (
            <Signup kcContext={kcContext} i18n={i18n} classes={{}} Template={Template} doUseDefaultCss={true} />
        );
    }

    return (
        <Suspense>
            <DefaultPage
                kcContext={kcContext}
                i18n={i18n}
                classes={{}}
                Template={passkeySkip(kcContext) ?? (hasSocial(kcContext) ? SocialFirst : Template)}
                doUseDefaultCss={true}
                UserProfileFormFields={UserProfileFormFields}
                doMakeUserConfirmPassword={true}
            />
        </Suspense>
    );
}

function hasSocial(kcContext: KcContext) {
    return "social" in kcContext && !!kcContext.social?.providers?.length && kcContext.realm.password;
}

/**
 * Sign in with Microsoft first, the email form below it: Microsoft sign-in needs no email code,
 * and new council mail often lands in DTU's Junk folder. Moved in the DOM, not with CSS order,
 * so keyboard order matches what is on screen.
 */
// eslint-disable-next-line @typescript-eslint/no-explicit-any -- as keycloakify's own PageProps
function SocialFirst(props: TemplateProps<any, I18n>) {
    return (
        <Template {...props} socialProvidersNode={null}>
            {props.socialProvidersNode}
            <p className="tc-or">{props.i18n.msg("tcOrUseEmail")}</p>
            {props.children}
        </Template>
    );
}

/**
 * Keycloak's passkey registration has no way out unless the app asked for it (cancelling the
 * browser prompt only offers "Try again"). After our "Add passkey?" offer that would trap the
 * student, so these pages get a link that restarts sign-in: the password works, and the offer
 * is not asked again (ADR-002 §5, "Passkey not supported or cancelled").
 */
function passkeySkip(kcContext: KcContext) {
    if ((kcContext.pageId !== "webauthn-register.ftl" && kcContext.pageId !== "webauthn-error.ftl") || kcContext.isAppInitiatedAction) {
        return undefined;
    }
    const restart = kcContext.url.loginRestartFlowUrl;
    // eslint-disable-next-line @typescript-eslint/no-explicit-any -- as keycloakify's own PageProps
    return function TemplateWithSkip(props: TemplateProps<any, I18n>) {
        return (
            <Template {...props}>
                {props.children}
                <p className="tc-passkey-skip">
                    <a id="tc-passkey-skip" href={restart}>
                        {props.i18n.msg("tcPasskeySkip")}
                    </a>
                </p>
            </Template>
        );
    };
}

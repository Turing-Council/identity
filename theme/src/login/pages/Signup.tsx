// ADR-002 sign-up pages, served for the provider's templates (providers/tc-signup README, "Pages and
// form fields"): same field names and values, posted to the same URLs.
import { useState, type InputHTMLAttributes, type ReactNode } from "react";
import { getKcClsx } from "keycloakify/login/lib/kcClsx";
import { kcSanitize } from "keycloakify/lib/kcSanitize";
import type { PageProps } from "keycloakify/login/pages/PageProps";
import type { KcContext } from "../KcContext";
import type { I18n } from "../i18n";

type TcPageId = "tc-signup-email.ftl" | "tc-signup-code.ftl" | "tc-signup-about.ftl" | "tc-signup-confirm.ftl" | "tc-app-opt-in.ftl" | "tc-offer-passkey.ftl";
export type TcKcContext = Extract<KcContext, { pageId: TcPageId }>;

export function isTcPage(kcContext: KcContext): kcContext is TcKcContext {
    return kcContext.pageId.startsWith("tc-");
}

export default function Signup(props: PageProps<TcKcContext, I18n>) {
    const { kcContext, i18n, doUseDefaultCss, Template, classes } = props;
    const { kcClsx } = getKcClsx({ doUseDefaultCss, classes });
    const { msg, msgStr } = i18n;
    const { url, messagesPerField } = kcContext;
    const [showPassword, setShowPassword] = useState(false);

    const primary = kcClsx("kcButtonClass", "kcButtonPrimaryClass", "kcButtonBlockClass", "kcButtonLargeClass");
    const secondary = kcClsx("kcButtonClass", "kcButtonDefaultClass", "kcButtonBlockClass", "kcButtonLargeClass");
    const link = "tc-link-button";

    // One input with its label and inline error; the error text comes resolved (and sanitized) from Keycloak.
    const field = (name: string, label: ReactNode, input: Omit<InputHTMLAttributes<HTMLInputElement>, "name" | "id">, after?: ReactNode) => {
        const error = messagesPerField.existsError(name);
        return (
            <div className={kcClsx("kcFormGroupClass")}>
                <label htmlFor={name} className={kcClsx("kcLabelClass")}>
                    {label}
                </label>
                <input
                    id={name}
                    name={name}
                    className={kcClsx("kcInputClass")}
                    aria-invalid={error || undefined}
                    aria-describedby={error ? `input-error-${name}` : undefined}
                    {...input}
                />
                {after}
                {error && (
                    <span
                        id={`input-error-${name}`}
                        className={kcClsx("kcInputErrorMessageClass")}
                        aria-live="polite"
                        dangerouslySetInnerHTML={{ __html: kcSanitize(messagesPerField.get(name)) }}
                    />
                )}
            </div>
        );
    };

    const page = (header: ReactNode, body: ReactNode, opts: { displayMessage?: boolean; info?: ReactNode } = {}) => (
        <Template
            kcContext={kcContext}
            i18n={i18n}
            doUseDefaultCss={doUseDefaultCss}
            classes={classes}
            headerNode={header}
            displayMessage={opts.displayMessage ?? true}
            displayInfo={opts.info !== undefined}
            infoNode={opts.info}
        >
            {body}
        </Template>
    );

    switch (kcContext.pageId) {
        case "tc-signup-email.ftl":
            return page(
                msg("tcSignupEmailTitle"),
                <form id="tc-signup-email" className={kcClsx("kcFormClass")} action={url.loginAction} method="post" noValidate>
                    <input type="hidden" name="step" value="email" />
                    {field("email", msg("tcSignupEmailLabel"), {
                        type: "email",
                        autoComplete: "email",
                        autoFocus: true,
                        defaultValue: kcContext.tcEmail
                    })}
                    <div className={kcClsx("kcFormGroupClass")}>
                        <button className={primary} type="submit">
                            {msg("doContinue")}
                        </button>
                    </div>
                </form>,
                {
                    displayMessage: !messagesPerField.existsError("email"),
                    info: (
                        <>
                            <p>
                                <a href={url.loginUrl}>{msg("tcSignupUseMicrosoft")}</a>
                            </p>
                            <a href={url.loginUrl}>{msg("tcSignupHaveAccount")}</a>
                        </>
                    )
                }
            );

        case "tc-signup-code.ftl":
            return page(
                msg("tcSignupCodeTitle"),
                <>
                    <p>{msg("tcSignupCodeSent", kcContext.tcEmail)}</p>
                    {/* Up front, not in the footer: council mail often lands in Outlook's Junk folder. */}
                    <p className="tc-hint">{msg("tcSignupSpamHint")}</p>
                    {/* One form: the pressed button's step says what to do. */}
                    <form id="tc-signup-code" className={kcClsx("kcFormClass")} action={url.loginAction} method="post" noValidate>
                        {field("code", msg("tcSignupCodeLabel"), {
                            type: "text",
                            inputMode: "numeric",
                            autoComplete: "one-time-code",
                            maxLength: 6,
                            autoFocus: true
                        })}
                        <div className={kcClsx("kcFormGroupClass")}>
                            <button className={primary} type="submit" name="step" value="code">
                                {msg("doContinue")}
                            </button>
                        </div>
                        <div className={`${kcClsx("kcFormGroupClass")} tc-link-row`}>
                            <button className={link} type="submit" name="step" value="resend" formNoValidate>
                                {msg("tcSignupResend")}
                            </button>
                            <button className={link} type="submit" name="step" value="change" formNoValidate>
                                {msg("tcSignupChangeEmail")}
                            </button>
                        </div>
                    </form>
                </>,
                { displayMessage: !messagesPerField.existsError("code") }
            );

        case "tc-signup-about.ftl":
            return page(
                msg("tcSignupAboutTitle"),
                <form id="tc-signup-about" className={kcClsx("kcFormClass")} action={url.loginAction} method="post" noValidate>
                    <input type="hidden" name="step" value="about" />
                    {/* Lets password managers save the new account under the right address. */}
                    <input type="hidden" name="username" autoComplete="username" value={kcContext.tcEmail} />
                    {field("firstName", msg("firstName"), { type: "text", autoComplete: "given-name", defaultValue: kcContext.tcFirstName, autoFocus: true })}
                    {field(
                        "lastName",
                        <>
                            {msg("lastName")} {msg("tcSignupOptional")}
                        </>,
                        { type: "text", autoComplete: "family-name", defaultValue: kcContext.tcLastName }
                    )}
                    {field(
                        "password",
                        msg("password"),
                        {
                            type: showPassword ? "text" : "password",
                            autoComplete: "new-password",
                            minLength: 12,
                            maxLength: 128,
                            "aria-describedby": messagesPerField.existsError("password") ? "tc-password-hint input-error-password" : "tc-password-hint"
                        },
                        <>
                            <label className="tc-checkbox">
                                <input type="checkbox" checked={showPassword} onChange={e => setShowPassword(e.target.checked)} /> {msg("tcSignupShowPassword")}
                            </label>
                            <span id="tc-password-hint" className="tc-hint">
                                {msg("tcSignupPasswordHint")}
                            </span>
                        </>
                    )}
                    <div className={kcClsx("kcFormGroupClass")}>
                        <label className="tc-checkbox">
                            <input type="checkbox" name="allApps" value="on" defaultChecked={kcContext.tcAllApps} /> {msg("tcSignupAllApps")}
                        </label>
                    </div>
                    <div className={kcClsx("kcFormGroupClass")}>
                        <button className={primary} type="submit">
                            {msg("tcSignupCreate")}
                        </button>
                    </div>
                </form>,
                { displayMessage: !messagesPerField.existsError("firstName", "lastName", "password") }
            );

        case "tc-signup-confirm.ftl":
            // The link's GET page: only this POST continues, so mail scanners that prefetch links do nothing.
            return page(
                msg("tcSignupConfirmTitle"),
                <form id="tc-signup-confirm" className={kcClsx("kcFormClass")} action={kcContext.tcConfirmUrl} method="post">
                    <input type="hidden" name="token" value={kcContext.tcToken} />
                    <p>{msg("tcSignupConfirmText", kcContext.tcEmail)}</p>
                    <div className={kcClsx("kcFormGroupClass")}>
                        <button className={primary} type="submit">
                            {msg("doContinue")}
                        </button>
                    </div>
                </form>
            );

        case "tc-app-opt-in.ftl":
            return page(
                msg("tcAppOptInTitle", kcContext.tcAppName),
                <form id="tc-app-opt-in" className={kcClsx("kcFormClass")} action={url.loginAction} method="post">
                    <p>{msg("tcAppOptInText")}</p>
                    <div className={kcClsx("kcFormGroupClass")}>
                        <button className={primary} type="submit" name="answer" value="yes">
                            {msg("tcAppOptInYes")}
                        </button>
                        <button className={secondary} type="submit" name="answer" value="no">
                            {msg("tcAppOptInNo")}
                        </button>
                    </div>
                </form>
            );

        case "tc-offer-passkey.ftl":
            return page(
                msg("tcPasskeyTitle"),
                <form id="tc-offer-passkey" className={kcClsx("kcFormClass")} action={url.loginAction} method="post">
                    <p>{msg("tcPasskeyText")}</p>
                    <div className={kcClsx("kcFormGroupClass")}>
                        {/* Hidden where the browser has no WebAuthn: the offer is then just "Not now". */}
                        {typeof window.PublicKeyCredential !== "undefined" && (
                            <button className={primary} type="submit" name="answer" value="add">
                                {msgStr("tcPasskeyAdd")}
                            </button>
                        )}
                        <button className={secondary} type="submit" name="answer" value="later">
                            {msgStr("tcPasskeyLater")}
                        </button>
                    </div>
                </form>
            );
    }
}

import type { ExtendKcContext } from "keycloakify/login";
import type { KcEnvName, ThemeName } from "../kc.gen";

export type KcContextExtension = {
    themeName: ThemeName;
    properties: Record<KcEnvName, string>;
};

// The sign-up provider's pages (providers/tc-signup README, "Pages and form fields"). Keycloakify
// finds the page ids in this file and generates an .ftl for each, which wins over the provider's.
export type KcContextExtensionPerPage = {
    "tc-signup-email.ftl": { tcEmail: string };
    "tc-signup-code.ftl": { tcEmail: string };
    "tc-signup-about.ftl": { tcEmail: string; tcFirstName: string; tcLastName: string; tcAllApps: boolean };
    "tc-signup-confirm.ftl": { tcEmail: string; tcToken: string; tcConfirmUrl: string };
    "tc-app-opt-in.ftl": { tcAppName: string };
    // eslint-disable-next-line @typescript-eslint/no-empty-object-type
    "tc-offer-passkey.ftl": {};
};

export type KcContext = ExtendKcContext<KcContextExtension, KcContextExtensionPerPage>;

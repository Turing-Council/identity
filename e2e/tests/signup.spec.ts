// ADR-002 §6: the email-first sign-up end to end, in the CI realm turing-council-test (SMTP -> Mailpit).
// Env: KC_URL, MAILPIT_URL, KEYCLOAK_CLIENT_ID / KEYCLOAK_CLIENT_SECRET (master bootstrap client).
import { expect, test, type Browser, type Page } from "@playwright/test";
import { createHash, randomBytes } from "node:crypto";

const KC = process.env.KC_URL ?? "http://localhost:8080";
const MAILPIT = process.env.MAILPIT_URL ?? "http://127.0.0.1:18025";
const REALM = "turing-council-test";
const R = `${KC}/realms/${REALM}`;
const PASSWORD = "correct horse battery staple";
const APP = "http://localhost:3000"; // compass_test's dev redirects; playwright.config.ts serves it
const WEB = { clientId: "dtu-compass-web", redirect: `${APP}/api/auth/callback` };
// A second council web app, created by the tests (tofu has only one per realm).
const OTHER = { clientId: "e2e-council-app", redirect: `${APP}/other/callback`, name: "E2E App" };

const verifier = randomBytes(32).toString("hex");
const challenge = createHash("sha256").update(verifier).digest("base64url");

const newEmail = () => `e2e-${randomBytes(6).toString("hex")}@student.dtu.dk`;

function authUrl(client: { clientId: string; redirect: string }) {
    const q = new URLSearchParams({
        client_id: client.clientId,
        redirect_uri: client.redirect,
        response_type: "code",
        scope: "openid",
        state: "e2e-state",
        code_challenge: challenge,
        code_challenge_method: "S256"
    });
    return `${R}/protocol/openid-connect/auth?${q}`;
}

async function admin(path: string, init: RequestInit = {}) {
    const tok = await fetch(`${KC}/realms/master/protocol/openid-connect/token`, {
        method: "POST",
        body: new URLSearchParams({
            grant_type: "client_credentials",
            client_id: process.env.KEYCLOAK_CLIENT_ID!,
            client_secret: process.env.KEYCLOAK_CLIENT_SECRET!
        })
    }).then(r => r.json());
    const res = await fetch(`${KC}/admin/realms/${REALM}${path}`, {
        ...init,
        headers: { Authorization: `Bearer ${tok.access_token}`, "Content-Type": "application/json" }
    });
    if (!res.ok && res.status !== 409) throw new Error(`${init.method ?? "GET"} ${path}: ${res.status}`);
    return res.status === 200 ? res.json() : null;
}

const userByEmail = async (email: string) => (await admin(`/users?exact=true&email=${encodeURIComponent(email)}`))[0];

/** The newest email to this address (polls Mailpit). */
async function mail(to: string, subject: RegExp): Promise<{ text: string; subject: string }> {
    for (let i = 0; i < 40; i++) {
        const found = await fetch(`${MAILPIT}/api/v1/search?query=${encodeURIComponent(`to:"${to}"`)}`).then(r => r.json());
        const msgs = (found.messages ?? []).filter((m: { Subject: string }) => subject.test(m.Subject));
        if (msgs.length > 0) {
            const m = await fetch(`${MAILPIT}/api/v1/message/${msgs[0].ID}`).then(r => r.json());
            return { text: m.Text, subject: m.Subject };
        }
        await new Promise(r => setTimeout(r, 250));
    }
    throw new Error(`no email "${subject}" to ${to}`);
}

const codeMail = async (to: string) => {
    const { text } = await mail(to, /is your Turing Council code/);
    return { code: text.match(/^\s*(\d{6})\s*$/m)![1], link: text.match(/(https?:\/\/\S+\/tc-signup\/confirm\?token=\S+)/)![1] };
};

const newPage = async (browser: Browser) => (await browser.newContext()).newPage();

/** From the app's sign-in to the "Check your email" page. */
async function startSignup(page: Page, email: string, client = WEB) {
    await page.goto(authUrl(client));
    await page.getByRole("link", { name: "Create account" }).click();
    await expect(page.locator("#kc-page-title")).toHaveText("Create your Turing Council account");
    await page.locator("#email").fill(email);
    await page.getByRole("button", { name: "Continue" }).click();
    await expect(page.locator("#kc-page-title")).toHaveText("Check your email");
}

async function aboutYou(page: Page, opts: { allApps?: boolean } = {}) {
    await expect(page.locator("#kc-page-title")).toHaveText("About you");
    await page.locator("#firstName").fill("Ada");
    await page.locator("#password").fill(PASSWORD);
    if (opts.allApps === false) await page.getByLabel("Use my account in all Turing Council apps").uncheck();
    await page.getByRole("button", { name: "Create account" }).click();
    await expect(page.locator("#kc-page-title")).toHaveText("Add a passkey?");
}

/** Sign-up by code, up to the passkey offer. */
async function signupByCode(page: Page, email: string, opts: { allApps?: boolean } = {}) {
    await startSignup(page, email);
    const { code } = await codeMail(email);
    await page.locator("#code").fill(code);
    await page.getByRole("button", { name: "Continue" }).click();
    await aboutYou(page, opts);
}

const expectApp = async (page: Page, client = WEB) => {
    await page.waitForURL(u => u.href.startsWith(client.redirect));
    const u = new URL(page.url());
    expect(u.searchParams.get("state")).toBe("e2e-state");
    return u;
};

test("sign-up by code lands in the app, signed in, email verified", async ({ browser }) => {
    const page = await newPage(browser);
    const email = newEmail();
    await signupByCode(page, email);
    await page.getByRole("button", { name: "Not now" }).click();
    expect((await expectApp(page)).searchParams.get("code")).toBeTruthy();
    const user = await userByEmail(email);
    expect(user).toMatchObject({ emailVerified: true, firstName: "Ada" });
    expect(user.attributes?.["tc.apps"]).toBeUndefined(); // all apps
    expect(user.attributes?.["tc.passkey-offered"]).toEqual(["true"]);
});

test("sign-up by link in a second browser: confirm page, account ready; the first tab is closed", async ({ browser }) => {
    const first = await newPage(browser);
    const email = newEmail();
    await startSignup(first, email);
    const { code, link } = await codeMail(email);

    const second = await newPage(browser); // another browser: no cookies of the first
    await second.goto(link);
    await expect(second.locator("#kc-page-title")).toHaveText("Confirm your email");
    await expect(second.locator("#kc-content")).toContainText(email);
    await second.getByRole("button", { name: "Continue" }).click();
    await expect(second.locator("#kc-page-title")).toHaveText("About you");

    // The link a second time (another tab): spent.
    const again = await second.context().newPage();
    await again.goto(link); // the confirm page itself refuses it now
    await expect(again.locator("body")).toContainText("This link was already used.");

    // The link was used: the starting tab can't finish with the code.
    await first.locator("#code").fill(code);
    await first.getByRole("button", { name: "Continue" }).click();
    await expect(first.locator("#input-error-code")).toHaveText("The link in the email was opened. Finish on the device where you opened it.");

    await aboutYou(second);
    await second.getByRole("button", { name: "Not now" }).click();
    await second.waitForURL(/\/tc-signup\/done/);
    await expect(second.locator("#kc-page-title")).toContainText("Your account is ready.");
    expect((await userByEmail(email)).emailVerified).toBe(true);

    // After the sign-up finished, too: "already used", not "expired".
    await again.goto(link);
    await expect(again.locator("body")).toContainText("This link was already used.");

});

test("sign-up by link in the same browser that started it", async ({ browser }) => {
    const page = await newPage(browser);
    const email = newEmail();
    await startSignup(page, email);
    const { link } = await codeMail(email);
    const tab = await page.context().newPage(); // the email opened in another tab of the same browser
    await tab.goto(link);
    await expect(tab.locator("#kc-content")).toContainText(email);
    await tab.getByRole("button", { name: "Continue" }).click();
    await aboutYou(tab);
    await tab.getByRole("button", { name: "Not now" }).click();
    await tab.waitForURL(/\/tc-signup\/done/);
    await expect(tab.locator("#kc-page-title")).toContainText("Your account is ready.");
    // Signed in to the council in this browser: the app's own sign-in passes straight through.
    await page.goto(authUrl(WEB));
    expect((await expectApp(page)).searchParams.get("code")).toBeTruthy();
});

test("already registered: the same page, and an email that says so instead of a code", async ({ browser }) => {
    const email = newEmail();
    await admin("/users", {
        method: "POST",
        body: JSON.stringify({
            username: email,
            email,
            emailVerified: true,
            enabled: true,
            firstName: "Existing",
            credentials: [{ type: "password", value: PASSWORD, temporary: false }]
        })
    });
    const page = await newPage(browser);
    await startSignup(page, email); // "Check your email", as for a new address
    await expect(page.locator("#tc-signup-code")).toBeVisible();
    const { text } = await mail(email, /^Your Turing Council account$/);
    expect(text).toContain("you already have one");
    expect(text).not.toMatch(/^\s*\d{6}\s*$/m);
});

test("wrong code five times: a new code is needed, even the right one is refused", async ({ browser }) => {
    const page = await newPage(browser);
    const email = newEmail();
    await startSignup(page, email);
    const { code } = await codeMail(email);
    const wrong = code.replace(/^./, d => String((Number(d) + 1) % 10));
    const error = page.locator("#input-error-code");
    for (let i = 1; i <= 5; i++) {
        await page.locator("#code").fill(wrong);
        await page.getByRole("button", { name: "Continue" }).click();
        await expect(error).toHaveText(i < 5 ? "That code isn't right." : "Too many tries. Send a new code.");
    }
    await page.locator("#code").fill(code);
    await page.getByRole("button", { name: "Continue" }).click();
    await expect(error).toHaveText("Too many tries. Send a new code.");
});

test("opt-out at sign-up, then the opt-in question in a second council app", async ({ browser }) => {
    const existing = await admin(`/clients?clientId=${OTHER.clientId}`);
    if (existing.length === 0) {
        await admin("/clients", {
            method: "POST",
            body: JSON.stringify({
                clientId: OTHER.clientId,
                name: OTHER.name,
                publicClient: false,
                standardFlowEnabled: true,
                redirectUris: [OTHER.redirect],
                attributes: { "tc.council-app": "true" }
            })
        });
    }
    const page = await newPage(browser);
    const email = newEmail();
    await signupByCode(page, email, { allApps: false });
    await page.getByRole("button", { name: "Not now" }).click();
    await expectApp(page);
    expect((await userByEmail(email)).attributes["tc.apps"]).toEqual([WEB.clientId]);

    const signInIfAsked = async () => {
        await page.waitForLoadState();
        if (await page.locator("#password").isVisible()) {
            await page.locator("#username").fill(email);
            await page.locator("#password").fill(PASSWORD);
            await page.locator("#kc-login").click();
        }
    };

    await page.goto(authUrl(OTHER));
    await signInIfAsked();
    await expect(page.locator("#kc-page-title")).toHaveText(`Use your Turing Council account in ${OTHER.name}?`);
    await page.getByRole("button", { name: "No" }).click();
    expect((await expectApp(page, OTHER)).searchParams.get("error")).toBe("access_denied");

    await page.goto(authUrl(OTHER));
    await signInIfAsked();
    await page.getByRole("button", { name: "Yes, use it here" }).click();
    expect((await expectApp(page, OTHER)).searchParams.get("code")).toBeTruthy();
    expect((await userByEmail(email)).attributes["tc.apps"]).toEqual([WEB.clientId, OTHER.clientId]);
});

test("passkey offer: add a passkey with a virtual authenticator", async ({ browser }) => {
    const page = await newPage(browser);
    const cdp = await page.context().newCDPSession(page);
    await cdp.send("WebAuthn.enable");
    await cdp.send("WebAuthn.addVirtualAuthenticator", {
        options: { protocol: "ctap2", transport: "internal", hasResidentKey: true, hasUserVerification: true, isUserVerified: true }
    });
    page.on("dialog", d => d.accept()); // Keycloak's script asks for a label
    const email = newEmail();
    await signupByCode(page, email);
    await page.getByRole("button", { name: "Add passkey" }).click();
    await page.getByRole("button", { name: "Register" }).click();
    await expectApp(page);
    const creds = await admin(`/users/${(await userByEmail(email)).id}/credentials`);
    expect(creds.map((c: { type: string }) => c.type)).toContain("webauthn-passwordless");
});

test("passkey offer: cancelling the browser prompt doesn't trap the student", async ({ browser }) => {
    const ctx = await browser.newContext();
    // What the browser does when the student cancels its passkey prompt.
    await ctx.addInitScript(() => {
        navigator.credentials.create = () => Promise.reject(new DOMException("The operation was cancelled.", "NotAllowedError"));
    });
    const page = await ctx.newPage();
    const email = newEmail();
    await signupByCode(page, email);
    await page.getByRole("button", { name: "Add passkey" }).click();
    await page.getByRole("button", { name: "Register" }).click();
    await page.locator("#tc-passkey-skip").click(); // on Keycloak's error page ("Try again" only, without our link)
    await page.locator("#username").fill(email);
    await page.locator("#password").fill(PASSWORD);
    await page.locator("#kc-login").click();
    expect((await expectApp(page)).searchParams.get("code")).toBeTruthy(); // no offer again, straight to the app
});

test("a cross-site POST to /confirm is rejected and doesn't spend the link", async ({ browser }) => {
    const page = await newPage(browser);
    const email = newEmail();
    await startSignup(page, email);
    const { link } = await codeMail(email);
    const token = new URL(link).searchParams.get("token")!;

    const attacker = await newPage(browser);
    await attacker.setContent(
        `<form method="post" action="${R}/tc-signup/confirm"><input name="token" value="${token}"><button>go</button></form>`
    );
    await attacker.getByRole("button", { name: "go" }).click();
    await expect(attacker.locator("body")).toContainText("This request didn't come from the confirm page.");

    // The owner's link still works.
    await attacker.goto(link);
    await attacker.getByRole("button", { name: "Continue" }).click();
    await expect(attacker.locator("#kc-page-title")).toHaveText("About you");
});

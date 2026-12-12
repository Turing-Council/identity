import { defineConfig } from "@playwright/test";

// CI only (.github/workflows/tofu-pr.yml): needs the ephemeral Keycloak with the realm applied and Mailpit.
export default defineConfig({
    testDir: "tests",
    timeout: 60_000,
    expect: { timeout: 10_000 },
    retries: 0,
    workers: 4,
    fullyParallel: true,
    reporter: [["list"]],
    // Stands in for the apps' redirect_uri (http://localhost:3000, compass_test's dev redirect):
    // Playwright's routes don't see the redirect Keycloak answers with, so a real server must answer.
    webServer: {
        command: `node -e "require('http').createServer((q, r) => r.end('app')).listen(3000)"`,
        url: "http://localhost:3000/",
        reuseExistingServer: false
    },
    use: {
        baseURL: process.env.KC_URL ?? "http://localhost:8080",
        locale: "en-US",
        trace: "retain-on-failure"
    }
});

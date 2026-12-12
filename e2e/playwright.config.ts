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
    use: {
        baseURL: process.env.KC_URL ?? "http://localhost:8080",
        locale: "en-US",
        trace: "retain-on-failure"
    }
});

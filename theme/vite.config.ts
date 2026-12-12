import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { keycloakify } from "keycloakify/vite-plugin";

export default defineConfig({
    plugins: [
        react(),
        keycloakify({
            // Same name as the FreeMarker email theme in themes/turing-council: Keycloak picks a theme
            // per (name, type), so this jar's login type and the folder's email type combine (ADR-002).
            themeName: "turing-council",
            accountThemeImplementation: "none",
            keycloakVersionTargets: { "22-to-25": false, "all-other-versions": "turing-council-theme.jar" }
        })
    ]
});

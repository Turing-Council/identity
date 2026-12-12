# Our Keycloak image (ADR-002 §2, amends ADR-001): the pinned upstream image plus the React login
# theme jar (theme/), the email and account themes (themes/) and the build options, baked in by
# `kc.sh build`. Start it with `start --optimized`. Dependabot bumps both FROM lines.

# The theme jar: Vite + Keycloakify; keycloakify packs the jar with Maven.
FROM node:24-bookworm-slim@sha256:115c0283a4266dd3efe6c0cd3841738842d8fd66fb8b4fd2eebbaee2ff7d27b8 AS theme
RUN apt-get update && apt-get install -y --no-install-recommends maven && rm -rf /var/lib/apt/lists/*
WORKDIR /theme
COPY theme/package.json theme/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY theme/ ./
RUN npm run build-keycloak-theme

FROM quay.io/keycloak/keycloak:26.8.2
COPY --from=theme /theme/dist_keycloak/turing-council-theme.jar /opt/keycloak/providers/
COPY themes/turing-council /opt/keycloak/themes/turing-council
# Build options (were runtime flags in compose.yml). The experimental MCP features are server-wide,
# so they are pinned here with the image (ADR-001).
ENV KC_DB=postgres \
    KC_HEALTH_ENABLED=true \
    KC_METRICS_ENABLED=true \
    KC_FEATURES=cimd,resource-indicators
RUN /opt/keycloak/bin/kc.sh build

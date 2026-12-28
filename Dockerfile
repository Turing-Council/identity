# Our Keycloak image (ADR-002 §2, amends ADR-001): the pinned upstream image plus the React login
# theme jar (theme/), the sign-up provider jar (providers/tc-signup), the email and account themes
# (themes/) and the build options, baked in by `kc.sh build`. Start it with `start --optimized`. Dependabot bumps the FROM lines.

# The theme jar: Vite + Keycloakify; keycloakify packs the jar with Maven.
FROM node:26-bookworm-slim@sha256:4a5807762790d6e489c993634938788d597859e636be4c5219f4f3690119ba2f AS theme
RUN apt-get update && apt-get install -y --no-install-recommends maven && rm -rf /var/lib/apt/lists/*
WORKDIR /theme
COPY theme/package.json theme/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY theme/ ./
# keycloakify packs the jar with `mvn clean install` into its own repository under node_modules/.cache.
# Maven Central rate-limits CI runners (HTTP 429): Wagon backs off 5 s, doubling, and gives up at the
# cap (default 180 s, about 5 min in all); a 600 s cap waits about 10 min more. Keep the repository
# between builds too.
ENV MAVEN_OPTS="-Dmaven.wagon.httpconnectionManager.maxBackoffSeconds=600"
RUN --mount=type=cache,target=/theme/node_modules/.cache/keycloakify/.m2 \
    npm run build-keycloak-theme

# The sign-up provider jar; built against the Keycloak SPI pinned in its pom (keep it equal to the tag below).
FROM maven:3-eclipse-temurin-21@sha256:cb4a3b073836d89b4d9d5589abac7d3d4bf1fc68fb748a8aae5c5b31ae877f9c AS provider
WORKDIR /provider
COPY providers/tc-signup/pom.xml ./
COPY providers/tc-signup/src ./src
# The unit tests run in the Provider workflow. Maven Central rate-limits CI runners (HTTP 429), so
# retry more and keep the repository between builds.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q package -DskipTests -Daether.transport.http.retryHandler.count=8

FROM quay.io/keycloak/keycloak:26.8.4-2
COPY --from=theme /theme/dist_keycloak/turing-council-theme.jar /opt/keycloak/providers/
COPY --from=provider /provider/target/tc-signup-*.jar /opt/keycloak/providers/
COPY themes/turing-council /opt/keycloak/themes/turing-council
# Build options (were runtime flags in compose.yml). The experimental MCP features are server-wide,
# so they are pinned here with the image (ADR-001).
ENV KC_DB=postgres \
    KC_HEALTH_ENABLED=true \
    KC_METRICS_ENABLED=true \
    KC_FEATURES=cimd,resource-indicators
RUN /opt/keycloak/bin/kc.sh build

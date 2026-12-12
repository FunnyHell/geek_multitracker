# Сервер Yearbook. Собирать из корня репозитория:
#   docker build -f relayServer/Dockerfile -t yearbook-server .
# или через deploy/docker-compose.yml.

FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /src
COPY gradlew gradle.properties ./
COPY gradle gradle
# Только модуль сервера: без Android SDK и Kotlin/Native, сборка за пару минут.
RUN printf '%s\n' \
      'dependencyResolutionManagement { repositories { mavenCentral() } }' \
      'pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }' \
      'rootProject.name = "yearbook"' \
      'include(":relayServer")' > settings.gradle.kts \
 && touch build.gradle.kts
COPY relayServer relayServer
RUN chmod +x gradlew \
 && ./gradlew :relayServer:installDist --no-daemon --console=plain \
      -Dorg.gradle.jvmargs=-Xmx1g -Dorg.gradle.configuration-cache=false

FROM eclipse-temurin:21-jre-noble
# Связывает пакет в GHCR с репозиторием: без этого GITHUB_TOKEN не может опубликовать образ (denied).
LABEL org.opencontainers.image.source="https://github.com/FunnyHell/geek_multitracker" \
      org.opencontainers.image.description="Yearbook relay server: accounts, E2E sync, friends"
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 --home-dir /data --shell /usr/sbin/nologin yearbook \
 && mkdir -p /data && chown yearbook /data
COPY --from=build /src/relayServer/build/install/relayServer /opt/yearbook
USER yearbook
ENV RELAY_PORT=8090 RELAY_DATA=/data
VOLUME /data
EXPOSE 8090
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s CMD curl -fsS http://127.0.0.1:8090/health || exit 1
ENTRYPOINT ["/opt/yearbook/bin/relayServer"]

# One image serving the API and the web portal. Used for hosted previews (render.yaml) and,
# built with --build-arg EDITION=ON_PREMISE, for customers' own servers (deploy/on-premise).

FROM node:22-bookworm-slim AS web
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN npm ci
COPY web/ ./
RUN npm run build

FROM eclipse-temurin:21-jdk-noble AS core
WORKDIR /src
COPY services/core/ services/core/
COPY --from=web /src/web/dist web/dist
WORKDIR /src/services/core
RUN ./gradlew bootJar --no-daemon -x test

FROM eclipse-temurin:21-jre-noble
ARG EDITION=SAAS
ARG VERSION=dev
LABEL org.opencontainers.image.title="NexusPrism ERP" \
      org.opencontainers.image.vendor="Pollux Solutions" \
      org.opencontainers.image.version="${VERSION}" \
      ke.nexusprism.edition="${EDITION}"
RUN apt-get update \
    && apt-get install -y --no-install-recommends postgresql-client \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=core /src/services/core/build/libs/nexusprism-core-*.jar /app/app.jar
COPY infra/deploy/entrypoint.sh /app/entrypoint.sh
RUN echo "${EDITION}" > /app/EDITION && echo "${VERSION}" > /app/VERSION
EXPOSE 8080
ENTRYPOINT ["/app/entrypoint.sh"]

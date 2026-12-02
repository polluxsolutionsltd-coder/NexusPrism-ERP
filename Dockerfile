# One image serving the API and the web portal. Used for hosted previews (render.yaml).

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
RUN apt-get update \
    && apt-get install -y --no-install-recommends postgresql-client \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=core /src/services/core/build/libs/nexusprism-core-*.jar /app/app.jar
COPY infra/deploy/entrypoint.sh /app/entrypoint.sh
EXPOSE 8080
ENTRYPOINT ["/app/entrypoint.sh"]

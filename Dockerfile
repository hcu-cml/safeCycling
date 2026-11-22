FROM node:22-alpine AS frontend-build
WORKDIR /build
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/index.html frontend/vite.config.js ./
COPY frontend/src ./src
RUN npm run build

FROM nginx:1.28-alpine AS web
COPY docker/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=frontend-build /build/dist/ /usr/share/nginx/html/

FROM python:3.12-slim-bookworm AS api
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
WORKDIR /app
COPY pyproject.toml README.md ./
COPY src ./src
RUN pip install --no-cache-dir '.[webapp]'
COPY data/boundaries/germany_vg250_sta.geojson /app/data/boundaries/
ENV GERMANY_BOUNDARY_GEOJSON=/app/data/boundaries/germany_vg250_sta.geojson
CMD ["python", "-m", "safe_cycling.api.routing_server", "--host", "0.0.0.0"]

FROM maven:3.9-eclipse-temurin-21 AS graphhopper-build
WORKDIR /build
COPY graphhopper-safe-cycling/pom.xml ./
COPY graphhopper-safe-cycling/src ./src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-noble AS graphhopper
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app/graphhopper-safe-cycling
COPY --from=graphhopper-build /build/target/graphhopper-safe-cycling-0.1.0-SNAPSHOT.jar ./server.jar
COPY --from=graphhopper-build /build/target/lib ./lib
COPY config/graphhopper/safe-cycling-germany-web.yml config/graphhopper/safe_cycling_coefficients.json /app/config/graphhopper/
CMD ["java", "-jar", "server.jar", "server", "../config/graphhopper/safe-cycling-germany-web.yml"]

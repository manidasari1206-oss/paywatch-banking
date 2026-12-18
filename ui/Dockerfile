# syntax=docker/dockerfile:1.7
# Build context is the ui folder (compose does this for you, profile "app").

# ---- 1. build: node compiles the static site ----
FROM node:22-alpine AS build
WORKDIR /ui
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci
COPY . .
# Vite bakes these into the JS at build time: they are URLs the BROWSER uses, so they must be host-side
# addresses (localhost), not container names.
ARG VITE_API_BASE_URL=http://localhost:8000
ARG VITE_JAEGER_URL=http://localhost:16686
ARG VITE_GRAFANA_URL=http://localhost:3000
ARG VITE_KAFKA_UI_URL=http://localhost:8080
ARG VITE_PROMETHEUS_URL=http://localhost:9090
ENV VITE_API_BASE_URL=$VITE_API_BASE_URL VITE_JAEGER_URL=$VITE_JAEGER_URL \
    VITE_GRAFANA_URL=$VITE_GRAFANA_URL VITE_KAFKA_UI_URL=$VITE_KAFKA_UI_URL \
    VITE_PROMETHEUS_URL=$VITE_PROMETHEUS_URL
RUN npm run build

# ---- 2. runtime: nginx serves the files, nothing else ----
FROM nginxinc/nginx-unprivileged:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /ui/dist /usr/share/nginx/html
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/healthz >/dev/null || exit 1

// All URLs the browser uses. Vite replaces import.meta.env.* at build time.
const env = import.meta.env;

const trim = (url: string) => url.replace(/\/+$/, '');

export const config = {
  // The UI talks ONLY to the API gateway
  apiBaseUrl: trim(env.VITE_API_BASE_URL ?? 'http://localhost:8000'),
  jaegerUrl: trim(env.VITE_JAEGER_URL ?? 'http://localhost:16686'),
  grafanaUrl: trim(env.VITE_GRAFANA_URL ?? 'http://localhost:3000'),
  kafkaUiUrl: trim(env.VITE_KAFKA_UI_URL ?? 'http://localhost:8080'),
  prometheusUrl: trim(env.VITE_PROMETHEUS_URL ?? 'http://localhost:9090'),
};

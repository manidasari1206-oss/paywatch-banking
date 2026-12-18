import { config } from './config';

// The gateway tags every server span with correlationId, so a tag search finds the whole trace.
// The service name is the entry point of every request: api-gateway.
export function jaegerLink(correlationId: string, base = config.jaegerUrl): string {
  const tags = JSON.stringify({ correlationId });
  return `${base}/search?service=api-gateway&tags=${encodeURIComponent(tags)}&lookback=1h`;
}

// Grafana Explore on the provisioned Loki datasource (uid "loki"): {service=~".+"} |= "<id>"
export function lokiLink(correlationId: string, base = config.grafanaUrl): string {
  const query = `{service=~".+"} |= "${correlationId.replace(/["\\]/g, '')}"`;
  const panes = {
    a: {
      datasource: 'loki',
      queries: [{ refId: 'A', expr: query, datasource: { type: 'loki', uid: 'loki' } }],
      range: { from: 'now-1h', to: 'now' },
    },
  };
  return `${base}/explore?schemaVersion=1&orgId=1&panes=${encodeURIComponent(JSON.stringify(panes))}`;
}

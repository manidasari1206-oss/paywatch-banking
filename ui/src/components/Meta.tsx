import { jaegerLink, lokiLink } from '../links';
import type { ResponseMeta } from '../api/client';

// Shown next to every answer: the correlation id and the two helper links.
export function CorrelationLinks({ id }: { id: string | null | undefined }) {
  if (!id) return <span className="muted">no correlation id</span>;
  return (
    <span className="corr">
      correlation id <code>{id}</code>{' '}
      <a href={jaegerLink(id)} target="_blank" rel="noreferrer">Jaeger trace</a>{' · '}
      <a href={lokiLink(id)} target="_blank" rel="noreferrer">Loki logs</a>
    </span>
  );
}

export function ResponseBar({ meta }: { meta: ResponseMeta | null }) {
  if (!meta) return null;
  return (
    <p className="response-bar">
      <span className={meta.status < 400 ? 'badge ok' : 'badge bad'}>HTTP {meta.status}</span>{' '}
      <CorrelationLinks id={meta.correlationId} />
    </p>
  );
}

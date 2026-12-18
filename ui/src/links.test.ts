import { describe, expect, it } from 'vitest';
import { jaegerLink, lokiLink } from './links';

describe('helper links', () => {
  it('jaeger link searches the correlationId tag on api-gateway', () => {
    const url = new URL(jaegerLink('abc-1', 'http://j'));
    expect(url.searchParams.get('service')).toBe('api-gateway');
    expect(JSON.parse(url.searchParams.get('tags')!)).toEqual({ correlationId: 'abc-1' });
  });

  it('loki link carries the query {service=~".+"} |= "<id>"', () => {
    const url = new URL(lokiLink('abc-1', 'http://g'));
    const panes = JSON.parse(url.searchParams.get('panes')!);
    expect(panes.a.queries[0].expr).toBe('{service=~".+"} |= "abc-1"');
  });
});

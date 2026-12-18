import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError, type ResponseMeta } from './client';

export type ApiState<T> =
  | { status: 'idle' }
  | { status: 'loading' }
  | { status: 'error'; message: string; meta: ResponseMeta | null }
  | { status: 'ok'; data: T; meta: ResponseMeta };

// GET `path` whenever it changes (null = do not load). reload() asks again.
export function useApi<T>(path: string | null): [ApiState<T>, () => void] {
  const [state, setState] = useState<ApiState<T>>(path ? { status: 'loading' } : { status: 'idle' });
  const latest = useRef(0);

  const load = useCallback(() => {
    if (!path) { setState({ status: 'idle' }); return; }
    const mine = ++latest.current; // ignore answers that arrive after a newer request started
    setState({ status: 'loading' });
    api.get<T>(path).then(
      (r) => { if (mine === latest.current) setState({ status: 'ok', data: r.data, meta: r.meta }); },
      (e: unknown) => {
        if (mine !== latest.current) return;
        const err = e instanceof ApiError ? e : null;
        setState({ status: 'error', message: err?.message ?? 'Unexpected error', meta: err?.meta ?? null });
      },
    );
  }, [path]);

  useEffect(load, [load]);
  return [state, load];
}

export type ManyState<T> =
  | { status: 'idle' }
  | { status: 'loading' }
  | { status: 'error' }
  | { status: 'ok'; data: T[] };

// GET several paths at once (e.g. the same list for each of the customer's accounts).
export function useApiMany<T>(paths: string[] | null): [ManyState<T>, () => void] {
  const [state, setState] = useState<ManyState<T>>({ status: 'idle' });
  const latest = useRef(0);
  const key = paths ? paths.join('|') : null;

  const load = useCallback(() => {
    if (!key) { setState({ status: 'idle' }); return; }
    const mine = ++latest.current;
    setState({ status: 'loading' });
    Promise.all(key.split('|').map((p) => api.get<T>(p))).then(
      (all) => { if (mine === latest.current) setState({ status: 'ok', data: all.map((r) => r.data) }); },
      () => { if (mine === latest.current) setState({ status: 'error' }); },
    );
  }, [key]);

  useEffect(load, [load]);
  return [state, load];
}

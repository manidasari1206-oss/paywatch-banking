import type { ReactNode } from 'react';
import type { ApiState } from '../api/useApi';
import { ResponseBar } from './Meta';
import { Skeleton } from './Ui';

export function Loading({ what = 'Loading' }: { what?: string }) {
  return <Skeleton rows={3} label={what} />;
}

export function ErrorBox({ message, onRetry }: { message: string; onRetry?: () => void }) {
  return (
    <div role="alert" className="error-box">
      <strong>Something went wrong.</strong> {message}
      {onRetry && <> <button type="button" onClick={onRetry}>Try again</button></>}
    </div>
  );
}

// One place that turns a useApi state into: nothing yet / spinner / error with retry / content.
export function Async<T>({ state, reload, children, idle }: {
  state: ApiState<T>; reload: () => void; children: (data: T) => ReactNode; idle?: ReactNode;
}) {
  switch (state.status) {
    case 'idle': return <>{idle ?? null}</>;
    case 'loading': return <Skeleton rows={4} />;
    case 'error': return (<><ResponseBar meta={state.meta} /><ErrorBox message={state.message} onRetry={reload} /></>);
    case 'ok': return (<><ResponseBar meta={state.meta} />{children(state.data)}</>);
  }
}

// For customer screens: never shows the technical error text, only a friendly one.
export function Friendly<T>({ state, reload, children, idle }: {
  state: { status: string; data?: T };
  reload: () => void; children: (data: T) => ReactNode; idle?: ReactNode;
}) {
  if (state.status === 'idle') return <>{idle ?? null}</>;
  if (state.status === 'loading') return <Skeleton rows={3} />;
  if (state.status === 'error') {
    return (
      <div role="alert" className="notice error">
        We are having trouble loading this right now. Please try again in a moment.{' '}
        <button type="button" className="secondary" onClick={reload}>Try again</button>
      </div>
    );
  }
  return <>{children(state.data as T)}</>;
}

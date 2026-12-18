import { useCallback, useState } from 'react';

export interface Payee { name: string; account: string }

// Saved payees live in this browser only, one list per signed-in customer.
const key = (customerId: number) => `paywatch.payees.${customerId}`;

function load(customerId: number): Payee[] {
  try {
    const v = JSON.parse(localStorage.getItem(key(customerId)) ?? '[]');
    return Array.isArray(v) ? v.filter((p) => p && typeof p.name === 'string' && typeof p.account === 'string') : [];
  } catch {
    return [];
  }
}

export function usePayees(customerId: number) {
  const [payees, setPayees] = useState<Payee[]>(() => load(customerId));
  const save = useCallback((p: Payee) => {
    const next = [...load(customerId).filter((x) => x.account !== p.account), p];
    localStorage.setItem(key(customerId), JSON.stringify(next));
    setPayees(next);
  }, [customerId]);
  const remove = useCallback((account: string) => {
    const next = load(customerId).filter((x) => x.account !== account);
    localStorage.setItem(key(customerId), JSON.stringify(next));
    setPayees(next);
  }, [customerId]);
  return { payees, save, remove };
}

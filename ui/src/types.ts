// Shapes of the gateway responses (copied from the service DTOs).
export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  instance?: string;
  correlationId?: string;
  [extra: string]: unknown;
}

export interface Customer { id: number; fullName: string; email: string; createdAt: string }
export interface Account {
  accountNumber: string; customerId: number; currency: string; status: string; balance: number; createdAt: string;
}
export interface StatementLine {
  lineId: number; journalEntryId: number; entryType: string; direction: 'CREDIT' | 'DEBIT';
  amount: number; description: string | null; createdAt: string;
}
export interface Page<T> { content: T[]; page: number; size: number; totalElements: number; totalPages: number }

export interface TransferRequest { fromAccount: string; toAccount: string; amount: number; note?: string }
export interface TransferResponse {
  id: number; fromAccount: string; toAccount: string; amount: number; note: string | null;
  status: string; failureReason: string | null; journalEntryId: number | null;
  correlationId: string; createdAt: string;
}

export interface Notification {
  id: number; eventId: string; recipientAccount: string; type: string; message: string;
  status: 'SENT' | 'SUPPRESSED' | string; channel: string; createdAt: string;
}

export interface ReconRun {
  id: number; trigger: string; startedAt: string; finishedAt: string | null; status: string;
  transfersChecked: number | null; eventsChecked: number | null; matched: number | null;
  discrepanciesFound: number | null; error: string | null;
}
export interface Discrepancy {
  id: number; type: string; discrepancyKey: string; transferId: number | null; account: string | null;
  expected: string | null; actual: string | null; details: string | null; status: 'OPEN' | 'RESOLVED';
  firstSeenRunId: number; lastSeenAt: string; resolvedAt: string | null;
}

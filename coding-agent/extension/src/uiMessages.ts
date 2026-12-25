// The messages between the extension and its two panels. The panels only draw. They decide nothing.
import type { FromEngine, Mode, TraceStep } from './protocol';

export type ToChat =
  | Exclude<FromEngine, { type: 'notice' }>
  | { type: 'reset' }
  | { type: 'user'; text: string; note?: string }
  | { type: 'notice'; text: string; level: 'info' | 'error' | 'table' }
  | { type: 'approval_closed'; approvalId: string; outcome: string }
  | { type: 'state'; running: boolean; mode: Mode };

export type FromChat =
  | { type: 'loaded' }
  | { type: 'send'; text: string }
  | { type: 'stop' }
  | { type: 'set_mode'; mode: Mode }
  | { type: 'show_diff'; approvalId: string }
  | { type: 'answer'; approvalId: string; answer: 'allow_once' | 'allow_always' | 'deny'; reason?: string };

export type ToInspector = { type: 'reset' } | { type: 'steps'; steps: TraceStep[] } | { type: 'detail'; stepId: number; record: unknown };
export type FromInspector = { type: 'loaded' } | { type: 'open'; stepId: number };

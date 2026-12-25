// The messages between this extension and the engine. See docs/protocol.md.

export const PROTOCOL_VERSION = 1;

export type Mode = 'default' | 'acceptEdits' | 'plan';

export interface EditorContext {
  activeFile: string;
  selection?: { text: string; startLine: number; endLine: number };
}

export type ToEngine =
  | { type: 'init'; protocolVersion: number; workspace: string; mode: Mode; config?: string; resumeSessionId?: string }
  | { type: 'user_message'; turnId: string; text: string; context?: EditorContext }
  | { type: 'approval_answer'; approvalId: string; answer: 'allow_once' | 'allow_always' | 'deny'; reason?: string }
  | { type: 'cancel'; turnId: string }
  | { type: 'set_mode'; mode: Mode }
  | { type: 'command'; requestId: string; name: string; args?: Record<string, unknown> }
  | { type: 'get_trace'; requestId: string; stepId: number };

export type Preview =
  | { kind: 'edit'; path: string; before: string | null; after: string }
  | { kind: 'command'; command: string; cwd: string }
  | { kind: 'other'; text: string };

/** One line of an old conversation. */
export interface ChatLine {
  fromUser: boolean;
  text: string;
}

export interface TodoItem {
  text: string;
  status: 'pending' | 'in_progress' | 'done';
}

export interface ApprovalRequest {
  type: 'approval_request';
  turnId: string;
  approvalId: string;
  callId: string;
  tool: string;
  title: string;
  rule: string;
  alwaysRule?: string;
  preview: Preview;
}

export interface TraceStep {
  type: 'trace_step';
  turnId: string;
  stepId: number;
  kind: 'model_call' | 'tool_call' | 'compaction';
  title: string;
  durationMs: number;
  costUsd?: number;
  failed?: boolean;
}

export interface UsageUpdate {
  type: 'usage_update';
  turnId: string;
  input: number;
  output: number;
  cacheRead: number;
  cacheWrite: number;
  turnCostUsd: number;
  sessionCostUsd: number;
  contextTokens?: number;
  contextBudget?: number;
}

/** One background task, see docs/background-agents.md. */
export interface BackgroundTask {
  id: string;
  project: string;
  text: string;
  state: 'queued' | 'running' | 'needs_review' | 'failed' | 'cancelled';
  /** What it waits for, or how it ended. */
  note: string;
  costUsd: number;
  branch: string;
  schedule: string | null;
  /** Paths. Missing if there is nothing to open. */
  workspace?: string;
  report?: string;
  diff?: string;
}

/** To the engine that runs background tasks, a process of its own. */
export type ToTasks = { requestId?: string } & (
  | { type: 'add_task'; project: string; text: string }
  | { type: 'cancel_task'; id: string }
  | { type: 'discard_task'; id: string; confirmed: boolean }
  | { type: 'get_steps'; id: string }
  | { type: 'get_step'; id: string; stepId: number }
);

export type FromTasks =
  | { type: 'tasks'; active: boolean; problem: string; tasks: BackgroundTask[] }
  | { type: 'task_result'; requestId: string; ok: boolean; data?: unknown; message?: string; needsConfirmation?: boolean };

export type FromEngine =
  | { type: 'ready'; protocolVersion: number; sessionId: string; model: string; mode: Mode; resumed?: boolean; lines?: ChatLine[] }
  | { type: 'notice'; turnId: string; text: string }
  | { type: 'text_delta'; turnId: string; text: string }
  | { type: 'thinking_delta'; turnId: string; text: string }
  | { type: 'stream_reset'; turnId: string; reason: string }
  | { type: 'tool_started'; turnId: string; callId: string; tool: string; title: string; input: unknown }
  | {
      type: 'tool_finished'; turnId: string; callId: string; tool: string;
      status: 'ok' | 'error' | 'denied' | 'cancelled'; text: string; durationMs: number;
    }
  | ApprovalRequest
  | { type: 'todo_update'; turnId: string; items: TodoItem[] }
  | UsageUpdate
  | {
      type: 'context_reduced'; turnId: string; reason: string;
      tokensBefore: number; tokensAfter: number;
    }
  | TraceStep
  | { type: 'trace_detail'; requestId: string; stepId: number; record: unknown }
  | { type: 'command_result'; requestId: string; ok: boolean; data?: unknown; message?: string }
  | { type: 'turn_finished'; turnId: string; reason: string; text: string; steps: number; costUsd: number }
  | { type: 'error'; code: string; message: string; fatal: boolean };

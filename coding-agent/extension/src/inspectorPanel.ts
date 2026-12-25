import { readFileSync } from 'node:fs';
import * as vscode from 'vscode';
import type { TraceStep } from './protocol';
import type { FromInspector, ToInspector } from './uiMessages';
import { webviewHtml } from './webviewHtml';

export interface TraceSource {
  steps(): TraceStep[] | Promise<TraceStep[]>;
  detail(stepId: number): Promise<unknown>;
}

/** Shows every step of the harness: what was sent, what came back, what was allowed and why. */
export class InspectorPanel {
  private panel?: vscode.WebviewPanel;

  constructor(private readonly extension: vscode.Uri, private readonly source: TraceSource, private readonly title = 'Agent Inspector') {}

  open(): void {
    if (this.panel) {
      this.panel.reveal();
      return void this.reload();
    }
    const panel = vscode.window.createWebviewPanel('codingAgent.inspector', this.title, vscode.ViewColumn.Beside, {
      enableScripts: true,
      retainContextWhenHidden: true,
      localResourceRoots: [vscode.Uri.joinPath(this.extension, 'media'), vscode.Uri.joinPath(this.extension, 'out', 'webview')],
    });
    this.panel = panel;
    panel.onDidDispose(() => (this.panel = undefined));
    panel.webview.onDidReceiveMessage((message: FromInspector) => void this.receive(message));
    const body = readFileSync(vscode.Uri.joinPath(this.extension, 'media', 'inspector.html').fsPath, 'utf8');
    panel.webview.html = webviewHtml(panel.webview, this.extension, 'inspector', body);
  }

  add(step: TraceStep): void {
    this.post({ type: 'steps', steps: [step] });
  }

  /** For a new session, whose steps are counted from the start again. */
  clear(): void {
    this.post({ type: 'reset' });
  }

  private async receive(message: FromInspector): Promise<void> {
    if (message.type === 'loaded') return this.reload();
    const record = await this.source.detail(message.stepId).catch((error: Error) => ({ error: error.message }));
    this.post({ type: 'detail', stepId: message.stepId, record });
  }

  private async reload(): Promise<void> {
    const steps = await Promise.resolve(this.source.steps()).catch(() => []); // for example while the engine restarts
    this.clear();
    this.post({ type: 'steps', steps });
  }

  private post(message: ToInspector): void {
    void this.panel?.webview.postMessage(message);
  }
}

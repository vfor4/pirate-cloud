import * as vscode from 'vscode';
import type { ApprovalRequest } from './protocol';

const SCHEME = 'coding-agent-preview';

/** Shows a proposed edit in VS Code's own diff editor. Both sides are read-only texts, nothing is on disk yet. */
export class DiffPreview implements vscode.TextDocumentContentProvider {
  private readonly texts = new Map<string, string>();

  register(): vscode.Disposable {
    return vscode.workspace.registerTextDocumentContentProvider(SCHEME, this);
  }

  provideTextDocumentContent(uri: vscode.Uri): string {
    return this.texts.get(uri.query) ?? '';
  }

  show(request: ApprovalRequest): void {
    if (request.preview.kind !== 'edit') return;
    const { path, before, after } = request.preview;
    const side = (name: string, text: string) => {
      const key = `${request.approvalId}-${name}`;
      this.texts.set(key, text);
      // The real file name at the end gives the right colours for the language.
      return vscode.Uri.from({ scheme: SCHEME, path: `/${path}`, query: key });
    };
    void vscode.commands.executeCommand(
      'vscode.diff', side('before', before ?? ''), side('after', after),
      `${path} (${before === null ? 'new file' : 'proposed change'})`, { preview: true, preserveFocus: true },
    );
  }

  close(approvalId: string): void {
    const isOurs = (tab: vscode.Tab) =>
      tab.input instanceof vscode.TabInputTextDiff && tab.input.modified.scheme === SCHEME
      && tab.input.modified.query === `${approvalId}-after`;
    const tabs = vscode.window.tabGroups.all.flatMap(group => group.tabs).filter(isOurs);
    if (tabs.length) void vscode.window.tabGroups.close(tabs);
    this.texts.delete(`${approvalId}-before`);
    this.texts.delete(`${approvalId}-after`);
  }
}

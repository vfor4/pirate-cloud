import { readFileSync } from 'node:fs';
import * as vscode from 'vscode';
import type { FromChat, ToChat } from './uiMessages';
import { webviewHtml } from './webviewHtml';

export class ChatView implements vscode.WebviewViewProvider {
  private view?: vscode.WebviewView;

  constructor(private readonly extension: vscode.Uri, private readonly onMessage: (message: FromChat) => void) {}

  resolveWebviewView(view: vscode.WebviewView): void {
    this.view = view;
    view.webview.options = {
      enableScripts: true,
      localResourceRoots: [vscode.Uri.joinPath(this.extension, 'media'), vscode.Uri.joinPath(this.extension, 'out', 'webview')],
    };
    view.webview.onDidReceiveMessage((message: FromChat) => this.onMessage(message));
    view.onDidDispose(() => (this.view = undefined));
    const body = readFileSync(vscode.Uri.joinPath(this.extension, 'media', 'chat.html').fsPath, 'utf8');
    view.webview.html = webviewHtml(view.webview, this.extension, 'chat', body);
  }

  post(message: ToChat): void {
    void this.view?.webview.postMessage(message);
  }
}

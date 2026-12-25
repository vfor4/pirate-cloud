import { randomBytes } from 'node:crypto';
import * as vscode from 'vscode';

/**
 * The page around a panel. The policy allows our own script and style and nothing else: no inline code, no requests
 * to the network, no images. So even if text from the model ended up as HTML, it could not do anything.
 */
export function webviewHtml(webview: vscode.Webview, extension: vscode.Uri, name: string, body: string): string {
  const nonce = randomBytes(16).toString('base64');
  const uri = (...path: string[]) => webview.asWebviewUri(vscode.Uri.joinPath(extension, ...path)).toString();
  return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src ${webview.cspSource}; script-src 'nonce-${nonce}';">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <link rel="stylesheet" href="${uri('media', 'style.css')}">
</head>
<body class="${name}">
${body}
<script type="module" nonce="${nonce}" src="${uri('out', 'webview', `${name}.js`)}"></script>
</body>
</html>`;
}

import { existsSync } from 'node:fs';
import { delimiter, join } from 'node:path';
import * as vscode from 'vscode';
import { AgentController } from './agentController';
import { ChatView } from './chatView';
import { DiffPreview } from './diffPreview';
import { EngineProcess } from './engineProcess';
import { InspectorPanel } from './inspectorPanel';
import type { EditorContext, Mode } from './protocol';
import type { ToChat } from './uiMessages';

const API_KEY = 'anthropicApiKey';

/** For the test that runs inside VS Code. */
export interface TestApi {
  controller: AgentController;
  onChatMessage: vscode.Event<ToChat>;
  setApiKey(key: string): Thenable<void>;
}

export function activate(context: vscode.ExtensionContext): TestApi | undefined {
  const folder = vscode.workspace.workspaceFolders?.[0];
  // package.json already keeps us out of untrusted workspaces. This is the second lock on the same door.
  if (!vscode.workspace.isTrusted || !folder) return undefined;

  const settings = () => vscode.workspace.getConfiguration('codingAgent');
  const log = vscode.window.createOutputChannel('Coding Agent');
  const chatMessages = new vscode.EventEmitter<ToChat>();
  const diffs = new DiffPreview();

  const controller: AgentController = new AgentController({
    workspace: folder.uri.fsPath,
    startMode: settings().get<Mode>('mode', 'default'),
    configFile: settings().get<string>('configFile'),
    startEngine: async handlers => {
      const key = (await context.secrets.get(API_KEY)) ?? (await askForApiKey(context));
      if (!key) return undefined;
      return new EngineProcess({
        ...handlers,
        java: findJava(settings().get<string>('javaPath')),
        libDir: join(context.extensionPath, 'engine', 'lib'),
        env: { ...process.env, ANTHROPIC_API_KEY: key, AGENT_RG: process.env['AGENT_RG'] ?? findRipgrep() },
        onLog: line => log.appendLine(line),
      });
    },
    prepareTurn: async () => {
      await vscode.workspace.saveAll(false);
      return editorContext();
    },
    showDiff: request => diffs.show(request),
    closeDiff: id => diffs.close(id),
    toChat: message => {
      chat.post(message);
      chatMessages.fire(message);
    },
    toInspector: step => inspector.add(step),
    clearInspector: () => inspector.clear(),
    pickRequest: async requests => {
      const items = requests.map((text, index) => ({ label: `${index + 1}  ${text}`, index })).reverse();
      const picked = await vscode.window.showQuickPick(items, { placeHolder: 'Go back to before which request?' });
      return picked?.index;
    },
  });
  const chat = new ChatView(context.extensionUri, message => void controller.handle(message));
  const inspector = new InspectorPanel(context.extensionUri, {
    steps: () => controller.steps,
    detail: stepId => controller.traceDetail(stepId),
  });

  context.subscriptions.push(
    log, chatMessages, diffs.register(), { dispose: () => controller.dispose() },
    vscode.window.registerWebviewViewProvider('codingAgent.chat', chat, { webviewOptions: { retainContextWhenHidden: true } }),
    vscode.commands.registerCommand('codingAgent.openInspector', () => inspector.open()),
    vscode.commands.registerCommand('codingAgent.stop', () => controller.handle({ type: 'stop' })),
    vscode.commands.registerCommand('codingAgent.restart', () => controller.restart()),
    vscode.commands.registerCommand('codingAgent.setApiKey', async () => {
      if (await askForApiKey(context)) controller.restart(); // a running engine only knows the old key
    }),
  );
  return context.extensionMode === vscode.ExtensionMode.Test
    ? { controller, onChatMessage: chatMessages.event, setApiKey: key => context.secrets.store(API_KEY, key) }
    : undefined;
}

async function askForApiKey(context: vscode.ExtensionContext): Promise<string | undefined> {
  const key = (await vscode.window.showInputBox({
    title: 'Anthropic API key',
    prompt: 'Stored in the secret storage of VS Code. The engine gets it as an environment variable.',
    password: true,
    ignoreFocusOut: true,
  }))?.trim();
  if (key) await context.secrets.store(API_KEY, key);
  return key || undefined;
}

function editorContext(): EditorContext | undefined {
  const editor = vscode.window.activeTextEditor;
  if (!editor || editor.document.uri.scheme !== 'file') return undefined;
  const { selection, document } = editor;
  return {
    activeFile: document.uri.fsPath,
    selection: selection.isEmpty
      ? undefined
      : { text: document.getText(selection), startLine: selection.start.line + 1, endLine: selection.end.line + 1 },
  };
}

function findJava(configured: string | undefined): string {
  const name = process.platform === 'win32' ? 'java.exe' : 'java';
  const folders = [process.env['JAVA_HOME'] && join(process.env['JAVA_HOME'], 'bin'), ...(process.env['PATH'] ?? '').split(delimiter)];
  const found = folders.filter((folder): folder is string => !!folder).map(folder => join(folder, name)).find(file => existsSync(file));
  return configured || found || name;
}

/** VS Code brings its own ripgrep. The place is not documented and may move, so the engine also works without it. */
function findRipgrep(): string | undefined {
  const name = process.platform === 'win32' ? 'rg.exe' : 'rg';
  const system = `${process.platform}-${process.arch}`;
  return ['node_modules.asar.unpacked', 'node_modules']
    .flatMap(base => [
      join(vscode.env.appRoot, base, '@vscode', 'ripgrep-universal', 'bin', system, name),
      join(vscode.env.appRoot, base, '@vscode', 'ripgrep', 'bin', name),
    ])
    .find(file => existsSync(file));
}

export function deactivate(): void {
  // The subscriptions stop the engine.
}

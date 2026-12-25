import * as vscode from 'vscode';
import { InspectorPanel } from './inspectorPanel';
import type { BackgroundTask } from './protocol';
import { isOver, TaskController } from './taskController';

const ICONS = { queued: 'clock', running: 'sync~spin', needs_review: 'eye', failed: 'error', cancelled: 'circle-slash' };

/** The Tasks view, its buttons and the notifications. A native list, so there is no HTML that could go wrong. */
export class TasksView implements vscode.TreeDataProvider<BackgroundTask> {
  private readonly change = new vscode.EventEmitter<void>();
  readonly onDidChangeTreeData = this.change.event;
  private readonly tree: vscode.TreeView<BackgroundTask>;
  private readonly inspectors = new Map<string, InspectorPanel>();

  constructor(private readonly extension: vscode.Uri, private readonly controller: TaskController) {
    this.tree = vscode.window.createTreeView('codingAgent.tasks', { treeDataProvider: this });
  }

  register(): vscode.Disposable {
    const command = (name: string, run: (task: BackgroundTask) => unknown) =>
      vscode.commands.registerCommand(`codingAgent.${name}`, async (task?: BackgroundTask) => {
        try {
          const chosen = task ?? (await this.pick());
          if (chosen) await run(chosen);
        } catch (error) {
          void vscode.window.showErrorMessage((error as Error).message);
        }
      });
    return vscode.Disposable.from(
      this.tree, this.change,
      command('taskReport', task => this.showReport(task)),
      command('taskDiff', task => this.showDiff(task)),
      command('taskInspector', task => this.inspect(task)),
      command('taskCancel', task => this.controller.cancel(task)),
      command('taskContinue', task => this.goOn(task)),
      command('taskDiscard', task => this.controller.discard(task)),
      vscode.commands.registerCommand('codingAgent.newTask', () => this.create()),
    );
  }

  // ---- the list ----

  refresh(): void {
    this.tree.message = this.controller.problem || undefined;
    this.change.fire();
  }

  /** Newest first. */
  getChildren(task?: BackgroundTask): BackgroundTask[] {
    return task ? [] : [...this.controller.tasks].reverse();
  }

  getTreeItem(task: BackgroundTask): vscode.TreeItem {
    const item = new vscode.TreeItem(task.text.split('\n')[0]!.slice(0, 100));
    item.id = task.id;
    item.description = [task.state.replace('_', ' '), task.costUsd ? `$${task.costUsd.toFixed(3)}` : '', task.project.split(/[\\/]/).pop()]
      .filter(Boolean).join(' · ');
    // A plain string. A MarkdownString could show links and pictures that come from the model.
    item.tooltip = [task.text, task.note, task.schedule && `Schedule: ${task.schedule}`, task.project].filter(Boolean).join('\n\n');
    item.iconPath = new vscode.ThemeIcon(ICONS[task.state]);
    // package.json looks for these words to decide which buttons to show.
    item.contextValue = [isOver(task) ? 'over' : 'open', task.report && 'report', task.diff && 'diff', task.workspace && 'copy']
      .filter(Boolean).join(' ');
    return item;
  }

  // ---- the buttons ----

  private async create(): Promise<void> {
    const text = (await vscode.window.showInputBox({
      title: 'New background task',
      prompt: 'An agent works on a copy of your last commit and leaves a branch for you to review.',
      ignoreFocusOut: true,
    }))?.trim();
    if (text) await this.controller.add(text).catch((error: Error) => vscode.window.showErrorMessage(error.message));
  }

  /** For a call from the command palette, where no line is selected. */
  private async pick(): Promise<BackgroundTask | undefined> {
    const items = this.getChildren().map(task => ({ label: task.text.split('\n')[0]!, description: task.state, task }));
    return (await vscode.window.showQuickPick(items, { placeHolder: 'Which task?' }))?.task;
  }

  private async showReport(task: BackgroundTask): Promise<void> {
    if (!task.report) throw new Error('There is no report for this task.');
    await vscode.commands.executeCommand('markdown.showPreview', vscode.Uri.file(task.report));
  }

  private async showDiff(task: BackgroundTask): Promise<void> {
    if (!task.diff) throw new Error('There are no changes to show.');
    await vscode.window.showTextDocument(vscode.Uri.file(task.diff), { preview: true });
  }

  private inspect(task: BackgroundTask): void {
    let inspector = this.inspectors.get(task.id);
    if (!inspector) {
      inspector = new InspectorPanel(this.extension, {
        steps: () => this.controller.steps(task.id),
        detail: stepId => this.controller.step(task.id, stepId),
      }, `Inspector: ${task.text.slice(0, 30)}`);
      this.inspectors.set(task.id, inspector);
    }
    inspector.open();
  }

  private async goOn(task: BackgroundTask): Promise<void> {
    if (!isOver(task) || !task.workspace) throw new Error('There is no finished working copy for this task.');
    const open = 'Open the working copy';
    const answer = await vscode.window.showInformationMessage('Go on with this task yourself?', {
      modal: true,
      detail: `VS Code opens the working copy in a new window. There, type /resume in the chat and choose ${task.id}. `
        + 'From then on it is a normal chat: commands run on your computer, and the agent asks you first.',
    }, open);
    if (answer === open) {
      await vscode.commands.executeCommand('vscode.openFolder', vscode.Uri.file(task.workspace), { forceNewWindow: true });
    }
  }

  // ---- for the controller ----

  async ended(task: BackgroundTask): Promise<void> {
    const text = `Background task ${task.state.replace('_', ' ')}: ${task.text.split('\n')[0]!.slice(0, 80)}. ${task.note}`;
    const buttons = [task.report && 'Report', task.diff && 'Changes'].filter((name): name is string => !!name);
    const show = task.state === 'failed' ? vscode.window.showWarningMessage : vscode.window.showInformationMessage;
    const answer = await show(text, ...buttons);
    if (answer === 'Report') await this.showReport(task);
    if (answer === 'Changes') await this.showDiff(task);
  }

  async confirm(question: string): Promise<boolean> {
    const answer = await vscode.window.showWarningMessage('Discard this task?', { modal: true, detail: question }, 'Discard');
    return answer === 'Discard';
  }
}

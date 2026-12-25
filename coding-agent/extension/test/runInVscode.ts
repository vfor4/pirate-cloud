// Starts a real VS Code with this extension and a fake API, and runs suite.ts inside of it. Opens a window for a moment.
import { spawn, spawnSync } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { startFakeApi } from './fakeApi';

function findVscode(): string {
  if (process.env['VSCODE_EXE']) return process.env['VSCODE_EXE'];
  const lookup = spawnSync(process.platform === 'win32' ? 'where' : 'which', ['code'], { encoding: 'utf8' });
  const script = lookup.stdout.split(/\r?\n/)[0] ?? '';
  const exe = join(dirname(script), '..', 'Code.exe');
  return process.platform === 'win32' && existsSync(exe) ? exe : script;
}

async function main(): Promise<number> {
  const extension = resolve(__dirname, '..', '..');
  const temp = mkdtempSync(join(tmpdir(), 'agent-vscode-'));
  const project = join(temp, 'price');
  mkdirSync(project);
  cpSync(join(extension, '..', 'samples', 'price'), project, { recursive: true, filter: source => !source.endsWith('out') });
  const api = await startFakeApi();
  const env: NodeJS.ProcessEnv = {
    ...process.env, ANTHROPIC_BASE_URL: api.url, JAVA_TOOL_OPTIONS: `-Duser.home=${join(temp, 'home')}`,
  };
  delete env['ELECTRON_RUN_AS_NODE']; // set if this runs in a terminal of VS Code. Then Code.exe would act like Node
  // Its own data folder, so that it does not touch the settings or windows of your normal VS Code.
  const child = spawn(findVscode(), [
    project, `--extensionDevelopmentPath=${extension}`, `--extensionTestsPath=${join(__dirname, 'suite.js')}`,
    `--user-data-dir=${join(temp, 'data')}`, `--extensions-dir=${join(temp, 'extensions')}`, '--disable-workspace-trust',
    '--skip-welcome', '--skip-release-notes', '--disable-updates', '--password-store=basic',
  ], { env });
  let output = '';
  child.stdout.on('data', data => (output += data));
  child.stderr.on('data', data => (output += data));
  const code = await new Promise<number>(done => child.on('exit', status => done(status ?? 1)));
  api.close();
  // VS Code logs a lot about itself. That only matters if something went wrong.
  console.log(code === 0 ? 'The test in VS Code passed.' : output);
  try {
    rmSync(temp, { recursive: true, force: true, maxRetries: 5, retryDelay: 500 });
  } catch {
    console.log(`Could not delete ${temp}`);
  }
  return code;
}

void main().then(code => process.exit(code));

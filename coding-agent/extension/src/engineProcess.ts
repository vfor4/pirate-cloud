import { type ChildProcessWithoutNullStreams, spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import type { FromEngine, ToEngine } from './protocol';

export interface EngineOptions<Message = FromEngine> {
  java: string;
  /** The folder with the jars of the engine. */
  libDir: string;
  env: NodeJS.ProcessEnv;
  /** What the program should do. */
  arguments?: string[];
  onMessage: (message: Message) => void;
  /** Log output of the engine. Never protocol messages. */
  onLog: (line: string) => void;
  /** Only called if the engine ended without dispose(). */
  onCrash: (reason: string) => void;
}

/** One running engine. Knows nothing about VS Code, so it can be tested with plain Node. */
export class EngineProcess<Send = ToEngine, Message = FromEngine> {
  private readonly process: ChildProcessWithoutNullStreams;
  private ended = false;

  constructor(private readonly options: EngineOptions<Message>) {
    // The working folder is ours and not the project: a project must not be able to slip in its own files.
    this.process = spawn(options.java, ['-cp', `${options.libDir}/*`, 'agent.Main', ...(options.arguments ?? ['--protocol'])], {
      cwd: options.libDir,
      env: options.env,
      windowsHide: true,
    });
    createInterface({ input: this.process.stdout }).on('line', line => this.receive(line));
    createInterface({ input: this.process.stderr }).on('line', line => options.onLog(line));
    this.process.on('error', error => this.crashed(`Cannot start ${options.java}: ${error.message}`));
    this.process.on('exit', code => this.crashed(`The engine ended with code ${code}`));
    // Writing to an engine that has just died raises an error here. "exit" reports the same thing.
    this.process.stdin.on('error', () => {});
  }

  send(message: Send): void {
    if (!this.ended) this.process.stdin.write(JSON.stringify(message) + '\n');
  }

  /**
   * Closing stdin tells the engine to stop its commands and to exit. Killing it at once could leave some behind.
   * Resolves when it is really gone, because only then can a new engine open the same session.
   */
  dispose(): Promise<void> {
    if (this.ended) return Promise.resolve();
    this.ended = true;
    this.process.stdin.end();
    const timer = setTimeout(() => this.process.kill(), 12_000);
    return new Promise(resolve => this.process.on('exit', () => {
      clearTimeout(timer);
      resolve();
    }));
  }

  private receive(line: string): void {
    let message: Message;
    try {
      message = JSON.parse(line) as Message;
    } catch {
      this.options.onLog(`Not a protocol message: ${line.slice(0, 200)}`);
      return;
    }
    if (!this.ended) this.options.onMessage(message);
  }

  private crashed(reason: string): void {
    if (this.ended) return;
    this.ended = true;
    this.options.onCrash(reason);
  }
}

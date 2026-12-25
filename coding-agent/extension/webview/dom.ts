/**
 * Builds an element. Text only ever goes in through textContent, never as HTML. So whatever the model or a tool
 * writes is shown as it is and can never become part of the page.
 */
export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K, className = '', text = '', ...children: Node[]
): HTMLElementTagNameMap[K] {
  const element = document.createElement(tag);
  if (className) element.className = className;
  if (text) element.textContent = text;
  element.append(...children);
  return element;
}

export function byId<T extends HTMLElement>(id: string): T {
  const element = document.getElementById(id);
  if (!element) throw new Error(`No element #${id}`);
  return element as T;
}

/** For text the user approves: shows invisible characters, because some can make a command look different. */
export function visible(text: string): string {
  return text.replace(/\r\n/g, '\n').replace(/[\p{Cc}\p{Cf}]/gu, char =>
    char === '\n' || char === '\t' ? char : `<U+${char.codePointAt(0)!.toString(16).toUpperCase().padStart(4, '0')}>`);
}

export function money(usd: number): string {
  return `$${usd.toFixed(4)}`;
}

declare function acquireVsCodeApi(): { postMessage(message: unknown): void };
export const vscode = acquireVsCodeApi();

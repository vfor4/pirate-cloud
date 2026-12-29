// Compares the code shown in classes.html with the real files. Run it after a change in the engine:
//   node docs/animation/check-classes.mjs
import { readFileSync } from 'node:fs';

const page = readFileSync(new URL('classes.html', import.meta.url), 'utf8');
const scenes = new Function(`${page.match(/const SCENES = [\s\S]*?\/\/ end of SCENES/)[0]}\nreturn SCENES;`)();
const steps = scenes.flatMap(({ name, steps }) => steps.map((step, index) => ({ ...step, place: `${name}, step ${index + 1}` })));
const trimmed = lines => lines.map(line => line.trim()).join('\n');

let wrong = 0;
steps.forEach(({ file, line, code, place }) => {
  const source = readFileSync(new URL(`../../engine/src/main/java/agent/${file}`, import.meta.url), 'utf8').split(/\r?\n/);
  const shown = trimmed(code.split('\n'));
  const length = code.split('\n').length;
  if (trimmed(source.slice(line - 1, line - 1 + length)) === shown) return;
  wrong++;
  const found = source.findIndex((_, start) => trimmed(source.slice(start, start + length)) === shown);
  console.error(`${place}: ${file}:${line}: ${found < 0 ? 'this code no longer exists' : `now in line ${found + 1}`}`);
});
console.log(wrong ? `${wrong} of ${steps.length} steps are out of date.` : `All ${steps.length} steps match the code.`);
process.exit(wrong ? 1 : 0);

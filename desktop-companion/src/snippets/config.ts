// v1.4 snippets: the `snippets` library of profile.json and the placeholder grammar — types and
// PURE validation. Expansion at press time lives in snippets/expand.ts (track T4).
//
// Grammar: literal text with placeholders `{date}`, `{time}`, `{datetime}`, `{clipboard}`.
// `{{` and `}}` are literal braces. Any other `{…}` or a lone brace is a validation error, so a
// typo shows up when the file is saved, not as odd text typed into someone's chat.

import type { ValidationError } from '../actions/validate.ts';

export const PLACEHOLDERS = ['date', 'time', 'datetime', 'clipboard'] as const;
export type Placeholder = (typeof PLACEHOLDERS)[number];

export const SNIPPET_LIMITS = {
  maxSnippets: 100,
  maxName: 32,
  maxText: 2000,
} as const;

export interface SnippetConfig {
  id: string;
  name: string;
  text: string;
}

export type TemplatePart = { kind: 'text'; text: string } | { kind: 'placeholder'; name: Placeholder };

export type TemplateResult = { ok: true; parts: TemplatePart[] } | { ok: false; message: string };

export function parseSnippetTemplate(text: string): TemplateResult {
  const parts: TemplatePart[] = [];
  let literal = '';
  const flush = (): void => {
    if (literal) parts.push({ kind: 'text', text: literal });
    literal = '';
  };
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (ch === '{' && text[i + 1] === '{') {
      literal += '{';
      i++;
    } else if (ch === '}' && text[i + 1] === '}') {
      literal += '}';
      i++;
    } else if (ch === '{') {
      const end = text.indexOf('}', i);
      const name = end === -1 ? undefined : text.slice(i + 1, end);
      if (name === undefined || !(PLACEHOLDERS as readonly string[]).includes(name)) {
        return { ok: false, message: `unknown placeholder at ${i}; use ${PLACEHOLDERS.map((p) => `{${p}}`).join(', ')} (or {{ for a literal brace)` };
      }
      flush();
      parts.push({ kind: 'placeholder', name: name as Placeholder });
      i = end;
    } else if (ch === '}') {
      return { ok: false, message: `lone "}" at ${i} (write }} for a literal brace)` };
    } else {
      literal += ch;
    }
  }
  flush();
  return { ok: true, parts };
}

type Raw = Record<string, unknown>;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

const ID_RE = /^[A-Za-z0-9_-]{1,64}$/;

export function validateSnippets(value: unknown, path: string, errors: ValidationError[]): SnippetConfig[] | undefined {
  const before = errors.length;
  if (!Array.isArray(value) || value.length > SNIPPET_LIMITS.maxSnippets) {
    errors.push({ path, message: `must be an array of at most ${SNIPPET_LIMITS.maxSnippets} snippets` });
    return undefined;
  }
  const ids = new Set<string>();
  const snippets: SnippetConfig[] = [];
  value.forEach((raw, i) => {
    const at = `${path}[${i}]`;
    if (!isRecord(raw)) return errors.push({ path: at, message: 'must be an object { "id", "name", "text" }' });
    const id = raw['id'];
    if (typeof id !== 'string' || !ID_RE.test(id)) errors.push({ path: `${at}.id`, message: 'must match [A-Za-z0-9_-]{1,64}' });
    else if (ids.has(id)) errors.push({ path: `${at}.id`, message: `duplicate snippet id "${id}"` });
    else ids.add(id);
    const name = raw['name'];
    if (typeof name !== 'string' || name.trim().length === 0 || name.length > SNIPPET_LIMITS.maxName) {
      errors.push({ path: `${at}.name`, message: `must be a non-empty string of at most ${SNIPPET_LIMITS.maxName} chars` });
    }
    const text = raw['text'];
    if (typeof text !== 'string' || text.length === 0 || text.length > SNIPPET_LIMITS.maxText) {
      errors.push({ path: `${at}.text`, message: `must be a non-empty string of at most ${SNIPPET_LIMITS.maxText} chars` });
    } else {
      const parsed = parseSnippetTemplate(text);
      if (!parsed.ok) errors.push({ path: `${at}.text`, message: parsed.message });
    }
    if (typeof id === 'string' && typeof name === 'string' && typeof text === 'string') snippets.push({ id, name, text });
  });
  return errors.length === before ? snippets : undefined;
}

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { parseSnippetTemplate, validateSnippets } from './config.ts';
import type { ValidationError } from '../actions/validate.ts';

describe('parseSnippetTemplate', () => {
  it('splits text and placeholders; {{ and }} are literal braces', () => {
    assert.deepEqual(parseSnippetTemplate('Hi {clipboard} at {time}, {{ok}}'), {
      ok: true,
      parts: [
        { kind: 'text', text: 'Hi ' },
        { kind: 'placeholder', name: 'clipboard' },
        { kind: 'text', text: ' at ' },
        { kind: 'placeholder', name: 'time' },
        { kind: 'text', text: ', {ok}' },
      ],
    });
    assert.deepEqual(parseSnippetTemplate('{date}{datetime}'), {
      ok: true,
      parts: [
        { kind: 'placeholder', name: 'date' },
        { kind: 'placeholder', name: 'datetime' },
      ],
    });
  });

  it('rejects unknown placeholders and lone braces', () => {
    for (const bad of ['{name}', '{date', 'a } b', '{ date }', '{}']) assert.equal(parseSnippetTemplate(bad).ok, false, bad);
  });
});

describe('validateSnippets', () => {
  it('accepts a library and rejects duplicates, bad ids and bad templates', () => {
    const errors: ValidationError[] = [];
    assert.deepEqual(validateSnippets([{ id: 'a', name: 'A', text: 'x {date}' }], 's', errors), [{ id: 'a', name: 'A', text: 'x {date}' }]);
    assert.deepEqual(errors, []);
    for (const bad of [
      [{ id: 'a', name: 'A', text: 'x' }, { id: 'a', name: 'B', text: 'y' }],
      [{ id: 'has space', name: 'A', text: 'x' }],
      [{ id: 'a', name: '', text: 'x' }],
      [{ id: 'a', name: 'A', text: '' }],
      [{ id: 'a', name: 'A', text: '{oops}' }],
      'not an array',
    ]) {
      const errs: ValidationError[] = [];
      assert.equal(validateSnippets(bad, 's', errs), undefined, JSON.stringify(bad));
      assert.ok(errs.length > 0);
    }
  });
});

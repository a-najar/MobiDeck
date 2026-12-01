import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { ACCESSIBILITY_HINT, accessibilityHint, describeFailure } from './executor.ts';

describe('describeFailure', () => {
  it('turns the osascript assistive-access error into an actionable message', () => {
    const stderr = '45:120: execution error: System Events got an error: osascript is not allowed assistive access. (-1719)';
    assert.equal(describeFailure(stderr, new Error('Command failed')), ACCESSIBILITY_HINT);
    assert.equal(describeFailure('… not allowed to send keystrokes. (1002)', new Error('x')), ACCESSIBILITY_HINT);
  });

  it('reports missing tools, timeouts and generic failures', () => {
    assert.match(describeFailure('', Object.assign(new Error('spawn'), { code: 'ENOENT' })), /not found/);
    assert.equal(describeFailure('', Object.assign(new Error('t'), { killed: true })), 'Action timed out');
    assert.equal(describeFailure('Unable to find application named Foo\nmore', new Error('x')), 'Action failed: Unable to find application named Foo');
  });
});

describe('accessibilityHint', () => {
  it('names the responsible app and says to quit and reopen it', () => {
    const hint = accessibilityHint('Android Studio');
    assert.match(hint, /Allow "Android Studio" in System Settings > Privacy & Security > Accessibility/);
    assert.match(hint, /quit and reopen Android Studio\.$/);
    assert.ok(hint.length <= 200);
  });

  it('falls back to "the app that started MobiDeck (your terminal)"', () => {
    assert.equal(ACCESSIBILITY_HINT, accessibilityHint(undefined));
    assert.match(ACCESSIBILITY_HINT, /the app that started MobiDeck \(your terminal\)/);
    assert.match(ACCESSIBILITY_HINT, /quit and reopen that app/);
    assert.ok(ACCESSIBILITY_HINT.length <= 200);
  });

  it('keeps very long app names within the 200-char result limit', () => {
    assert.ok(accessibilityHint('X'.repeat(300)).length <= 200);
  });

  it('describeFailure uses the injected hint', () => {
    const hint = accessibilityHint('MobiDeck');
    assert.equal(describeFailure('osascript is not allowed assistive access. (-1719)', new Error('x'), hint), hint);
  });
});

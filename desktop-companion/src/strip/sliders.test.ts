import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { INITIAL_ESTIMATE, READING_GRACE_MS, createSliderController } from './sliders.ts';
import { FakeSlider } from '../testing/strip-fakes.ts';

function setup(backend = new FakeSlider('volume')) {
  let t = 1000;
  const values: number[] = [];
  const errors: string[] = [];
  let available = 0;
  const slider = createSliderController({ backend, onValue: (v) => values.push(v), onError: (m) => errors.push(m), onAvailable: () => available++, now: () => t });
  return { slider, backend, values, errors, advance: (ms: number) => (t += ms), available: () => available };
}

describe('slider controller', () => {
  it('starts at the estimate, applies a slide and echoes the authoritative value', async () => {
    const { slider, backend, values } = setup();
    assert.equal(slider.value(), INITIAL_ESTIMATE);
    slider.slide(0.555);
    await slider.idle();
    assert.deepEqual(backend.applied, [{ target: 0.555, current: 0.5 }]);
    assert.equal(slider.value(), 0.56);
    assert.deepEqual(values, [0.56]);
  });

  it('coalesces rapid slides: one apply in flight, then only the latest target', async () => {
    const backend = new FakeSlider('volume');
    let release!: () => void;
    backend.gate = new Promise((r) => (release = r));
    const { slider, values } = setup(backend);
    slider.slide(0.1);
    slider.slide(0.2);
    slider.slide(0.3);
    slider.slide(1.7); // clamped
    assert.equal(backend.applied.length, 1, 'only one apply in flight');
    backend.gate = undefined;
    release();
    await slider.idle();
    assert.deepEqual(backend.applied.map((a) => a.target), [0.1, 1]);
    assert.deepEqual(values, [1], 'echoes once the latest target is applied');
  });

  it('follows external changes, but ignores readings during and right after its own apply', async () => {
    const { slider, values, advance } = setup();
    slider.reading(0.3); // first reading is always taken
    assert.deepEqual(values, [0.3]);
    slider.reading(0.302); // below half a step: no echo
    assert.deepEqual(values, [0.3]);
    slider.slide(0.8);
    slider.reading(0.3); // stale, apply in flight
    await slider.idle();
    slider.reading(0.3); // still within the grace period
    assert.equal(slider.value(), 0.8);
    advance(READING_GRACE_MS + 1);
    slider.reading(0.2); // volume keys on the computer
    assert.equal(slider.value(), 0.2);
    assert.deepEqual(values, [0.3, 0.8, 0.2]);
  });

  it('logs a failed apply and echoes the previous value (the phone snaps back)', async () => {
    const backend = new FakeSlider('volume');
    backend.fail = true;
    const { slider, values, errors } = setup(backend);
    slider.slide(0.9);
    await slider.idle();
    assert.deepEqual(values, [0.5]);
    assert.match(errors[0] ?? '', /volume: backend failed/);
  });

  it('needsReading backends become available on their first reading', () => {
    const { slider, available } = setup(new FakeSlider('brightness', { needsReading: true }));
    assert.equal(slider.available(), false);
    slider.reading(0.7);
    assert.equal(slider.available(), true);
    assert.equal(available(), 1);
  });
});

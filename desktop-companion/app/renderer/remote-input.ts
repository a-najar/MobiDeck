// v1.4 T5: the sidebar's "Remote input" card — an off-by-default switch that lets paired phones
// use trackpad & keyboard mode, and the pointer speed. Saves through `window.mobideckRemoteInput`
// (preload.cts) into settings.json; the companion then advertises `pointer` / `keyboard`.

import type { MobiDeckApi } from '../model.ts';
import type { RemoteInputApi, RemoteInputView } from '../remote-input-model.ts';

declare global {
  interface Window {
    mobideckRemoteInput: RemoteInputApi;
  }
}

function byId<T extends HTMLElement = HTMLElement>(id: string): T {
  const node = document.getElementById(id);
  if (!node) throw new Error(`#${id} missing`);
  return node as T;
}

function speedLabel(speed: number): string {
  return `${speed.toFixed(2).replace(/0$/, '')}×`;
}

export function initRemoteInput(api: MobiDeckApi): void {
  const remote = window.mobideckRemoteInput;
  const card = byId('remote-input');
  const toggle = byId<HTMLInputElement>('ri-enabled');
  const toggleText = byId('ri-enabled-text');
  const speed = byId<HTMLInputElement>('ri-speed');
  const speedValue = byId('ri-speed-value');
  const error = byId('ri-error');
  let view: RemoteInputView | undefined;
  let saving = false;

  const render = (): void => {
    card.hidden = view === undefined;
    if (!view) return;
    toggle.checked = view.enabled;
    toggleText.textContent = view.enabled ? 'On' : 'Off';
    speed.min = String(view.minPointerSpeed);
    speed.max = String(view.maxPointerSpeed);
    speed.value = String(view.pointerSpeed);
    speed.disabled = !view.enabled;
    speedValue.textContent = speedLabel(view.pointerSpeed);
  };

  const refresh = async (): Promise<void> => {
    if (saving) return;
    view = await remote.get();
    render();
  };

  const save = async (next: { enabled: boolean; pointerSpeed: number }): Promise<void> => {
    saving = true;
    try {
      const result = await remote.set(next);
      if (result.ok) {
        view = result.view;
        error.hidden = true;
      } else {
        error.textContent = result.message;
        error.hidden = false;
      }
    } finally {
      saving = false;
      render();
    }
  };

  toggle.addEventListener('change', () => {
    if (view) void save({ enabled: toggle.checked, pointerSpeed: view.pointerSpeed });
  });
  speed.addEventListener('input', () => {
    speedValue.textContent = speedLabel(Number(speed.value));
  });
  speed.addEventListener('change', () => {
    if (view) void save({ enabled: view.enabled, pointerSpeed: Number(speed.value) });
  });

  // Settings exist once the companion runs (and change on retry), so follow its state.
  api.onState(() => void refresh());
  void refresh();
}

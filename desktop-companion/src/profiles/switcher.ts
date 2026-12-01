// v1.4 profiles — several decks, switched from the phone (track T6). Interface only: without a
// switcher the server doesn't advertise `profiles` (and answers selectProfile FEATURE_DISABLED).
//
// Contract for T6:
// - Storage: the current <dataDir>/profile.json stays the profile with id "default"; further
//   decks live in <dataDir>/profiles/<id>.json (same schema, validated by validateProfileConfig).
//   The active id is settings.json `activeProfile` (see settings.ts).
// - `select(id)` makes it active for the whole desktop, persists that, and makes the companion
//   publish the new profile (layout to every phone; profile.id = the active id), then notifies
//   subscribers so the server broadcasts a `profiles` message.

import type { WireProfileSummary } from '../protocol.ts';

export type SelectOutcome = { ok: true } | { ok: false; code: 'UNKNOWN_PROFILE'; message: string } | { ok: false; code: 'FAILED'; message: string };

export interface ProfileSwitcher {
  activeId(): string;
  list(): WireProfileSummary[];
  select(id: string): Promise<SelectOutcome>;
  subscribe(listener: () => void): () => void;
}

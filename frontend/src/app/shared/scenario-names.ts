import { signal, untracked } from '@angular/core';

import { AcquisitionApi } from '../api/acquisition-api';
import { ScenarioInfo } from '../api/models';

interface Entry {
  name: string;
  deleted: boolean;
}

/**
 * Display names of scenarios, including deleted custom ones: the catalog lists only selectable scenarios, so an
 * unknown ID is looked up once by itself (the backend keeps deleted scenarios readable). One per page.
 */
export class ScenarioNames {
  private readonly entries = signal(new Map<string, Entry>());
  private readonly requested = new Set<string>();

  constructor(private readonly api: AcquisitionApi) {}

  /** The selectable scenarios, from the catalog. */
  addCatalog(scenarios: ScenarioInfo[]): void {
    this.entries.update((m) => {
      const next = new Map(m);
      scenarios.forEach((s) =>
        next.set(s.id, { name: s.displayName, deleted: s.archivedAt !== null }),
      );
      return next;
    });
  }

  /** Looks up IDs the catalog does not have, once each; call after the catalog is added. */
  resolve(ids: string[]): void {
    for (const id of new Set(ids)) {
      // Not tracked, so a page may call this from an effect without reacting to its own lookups.
      if (untracked(() => this.entries().has(id)) || this.requested.has(id)) {
        continue;
      }
      this.requested.add(id);
      this.api.scenario(id).subscribe({
        next: (s) => this.set(id, { name: s.displayName, deleted: s.archivedAt !== null }),
        error: () => this.set(id, { name: 'Unknown scenario', deleted: false }),
      });
    }
  }

  /** The display name, or the ID while it is still being looked up. */
  name(id: string): string {
    return this.entries().get(id)?.name ?? id;
  }

  /** The display name, or undefined if it is not known (yet). */
  known(id: string): string | undefined {
    return this.entries().get(id)?.name;
  }

  deleted(id: string): boolean {
    return this.entries().get(id)?.deleted ?? false;
  }

  private set(id: string, entry: Entry): void {
    this.entries.update((m) => new Map(m).set(id, entry));
  }
}

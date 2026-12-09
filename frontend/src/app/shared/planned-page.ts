import { Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute } from '@angular/router';
import { map } from 'rxjs';

/** A section that is part of the plan but not built yet; it says so instead of showing an empty page. */
@Component({
  selector: 'app-planned-page',
  template: `
    <header class="page-header">
      <h1 class="page-title">{{ data()?.['title'] }}</h1>
      <p class="page-subtitle">{{ data()?.['purpose'] }}</p>
    </header>
    <section class="card">
      <span class="badge violet">Coming next</span>
      <p class="hint">This section is built in a later step of the frontend work.</p>
    </section>
  `,
})
export class PlannedPage {
  protected readonly data = toSignal(inject(ActivatedRoute).data.pipe(map((d) => d as Record<string, string>)));
}

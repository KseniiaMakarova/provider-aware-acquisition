import { BreakpointObserver } from '@angular/cdk/layout';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatListModule } from '@angular/material/list';
import { MatSidenavModule } from '@angular/material/sidenav';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { map } from 'rxjs';

import { AcquisitionApi } from './api/acquisition-api';

export interface Section {
  path: string;
  label: string;
}

/** The sections of the application, in the order of the navigation. */
export const SECTIONS: Section[] = [
  { path: '/overview', label: 'Overview' },
  { path: '/accounts', label: 'Accounts' },
  { path: '/assessments', label: 'Assessments' },
  { path: '/experiments', label: 'Experiments' },
  { path: '/scenarios', label: 'Scenarios' },
  { path: '/strategies', label: 'Strategies' },
];

/** The application shell: navigation on the left (a menu on narrow screens) and the current section. */
@Component({
  imports: [
    MatButtonModule,
    MatListModule,
    MatSidenavModule,
    RouterLink,
    RouterLinkActive,
    RouterOutlet,
  ],
  selector: 'app-root',
  styleUrl: './app.css',
  templateUrl: './app.html',
})
export class App {
  private readonly api = inject(AcquisitionApi);

  protected readonly title = 'Provider-Aware Acquisition';
  protected readonly sections = SECTIONS;
  protected readonly narrow = toSignal(
    inject(BreakpointObserver).observe('(max-width: 800px)').pipe(map((state) => state.matches)),
    { initialValue: false },
  );
  /** Which data split the backend serves; only the final-evaluation (test) mode is announced. */
  protected readonly split = signal<string | null>(null);

  constructor() {
    this.api
      .records(0, 1)
      .pipe(takeUntilDestroyed())
      .subscribe({ next: (r) => this.split.set(r.split), error: () => this.split.set(null) });
  }
}

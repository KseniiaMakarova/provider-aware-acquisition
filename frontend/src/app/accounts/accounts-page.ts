import { DecimalPipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatTableModule } from '@angular/material/table';
import { Router } from '@angular/router';
import { EMPTY, Subject, catchError, debounceTime, distinctUntilChanged, switchMap, tap } from 'rxjs';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { RecordView } from '../api/models';
import { StartAssessmentDialog, StartAssessmentData } from './start-assessment-dialog';

/** The initial information shown for every account (the same three values the policies start from). */
export const INITIAL_COLUMNS = ['LIMIT_BAL', 'BILL_AMT1', 'PAY_AMT1'];

interface Query {
  page: number;
  size: number;
  search: string;
}

/**
 * The accounts of the served split with their initial information only. There is no risk column: a
 * risk estimate exists only inside an assessment. "Start assessment" opens the choice of strategy and
 * provider scenario.
 */
@Component({
  selector: 'app-accounts-page',
  imports: [DecimalPipe, MatButtonModule, MatFormFieldModule, MatInputModule, MatPaginatorModule, MatTableModule],
  templateUrl: './accounts-page.html',
  styleUrl: './accounts-page.css',
})
export class AccountsPage {
  private readonly api = inject(AcquisitionApi);
  private readonly dialog = inject(MatDialog);
  private readonly router = inject(Router);
  private readonly queries = new Subject<Query>();
  private readonly searches = new Subject<string>();

  protected readonly columns = ['account', ...INITIAL_COLUMNS, 'action'];
  protected readonly initialColumns = INITIAL_COLUMNS;
  protected readonly records = signal<RecordView[]>([]);
  protected readonly total = signal(0);
  protected readonly page = signal(0);
  protected readonly size = signal(15);
  protected readonly search = signal('');
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  constructor() {
    this.queries
      .pipe(
        distinctUntilChanged((a, b) => a.page === b.page && a.size === b.size && a.search === b.search),
        tap(() => this.loading.set(true)),
        switchMap((q) =>
          this.api.records(q.page, q.size, q.search).pipe(
            catchError((e: unknown) => {
              this.loading.set(false);
              this.error.set(errorMessage(e));
              return EMPTY;
            }),
          ),
        ),
        takeUntilDestroyed(),
      )
      .subscribe((response) => {
        this.records.set(response.records);
        this.total.set(response.total);
        this.loading.set(false);
        this.error.set(null);
      });
    this.searches.pipe(debounceTime(300), takeUntilDestroyed()).subscribe((text) => {
      this.search.set(text);
      this.page.set(0);
      this.load();
    });
    this.load();
  }

  protected onSearch(event: Event): void {
    this.searches.next((event.target as HTMLInputElement).value);
  }

  protected onPage(event: PageEvent): void {
    this.page.set(event.pageIndex);
    this.size.set(event.pageSize);
    this.load();
  }

  protected start(recordId: string): void {
    const data: StartAssessmentData = { recordId };
    this.dialog
      .open(StartAssessmentDialog, { data, width: '720px', maxWidth: '95vw', autoFocus: 'first-tabbable' })
      .afterClosed()
      .subscribe((sessionId?: string) => {
        if (sessionId) {
          void this.router.navigate(['/assessments', sessionId]);
        }
      });
  }

  private load(): void {
    this.queries.next({ page: this.page(), size: this.size(), search: this.search() });
  }
}

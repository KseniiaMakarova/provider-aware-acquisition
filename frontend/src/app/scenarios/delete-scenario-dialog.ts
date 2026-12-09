import { Component, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';

/** Asks before deleting a custom scenario and says what deleting does; closes with true to delete. */
@Component({
  selector: 'app-delete-scenario-dialog',
  imports: [MatButtonModule, MatDialogModule],
  template: `
    <h2 mat-dialog-title>Delete “{{ data.name }}”?</h2>
    <mat-dialog-content>
      <p>It will no longer be offered for new assessments and experiments.</p>
      <p>
        Assessments and experiment runs that used it are kept unchanged: each stored its own copy of
        the settings.
      </p>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button type="button" [mat-dialog-close]="false">Cancel</button>
      <button
        mat-flat-button
        type="button"
        class="danger"
        [mat-dialog-close]="true"
        data-testid="confirm-delete"
      >
        Delete scenario
      </button>
    </mat-dialog-actions>
  `,
  styles: '.danger { --mat-button-filled-container-color: var(--bad); }',
})
export class DeleteScenarioDialog {
  protected readonly data = inject<{ name: string }>(MAT_DIALOG_DATA);
}

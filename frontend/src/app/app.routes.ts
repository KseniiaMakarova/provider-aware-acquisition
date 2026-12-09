import { inject } from '@angular/core';
import { Router, Routes } from '@angular/router';

const planned = () => import('./shared/planned-page').then((m) => m.PlannedPage);

/** Every section is loaded when it is first opened, so the first page stays small. */
export const routes: Routes = [
  {
    path: '',
    pathMatch: 'full',
    // Links of the earlier single page (?session=<id>) open the assessment.
    redirectTo: ({ queryParams }) => {
      const session = queryParams['session'];
      return inject(Router).createUrlTree(session ? ['/assessments', session] : ['/accounts']);
    },
  },
  {
    path: 'accounts',
    loadComponent: () => import('./accounts/accounts-page').then((m) => m.AccountsPage),
    title: 'Accounts',
  },
  {
    path: 'assessments',
    loadComponent: () => import('./assessments/assessments-page').then((m) => m.AssessmentsPage),
    title: 'Assessments',
  },
  {
    path: 'assessments/:id',
    loadComponent: () => import('./assessments/assessment-page').then((m) => m.AssessmentPage),
    title: 'Assessment',
  },
  {
    path: 'overview',
    loadComponent: planned,
    title: 'Overview',
    data: {
      title: 'Overview',
      purpose: 'What the system does, the served data split, the model and reference versions, and recent work.',
    },
  },
  {
    path: 'experiments',
    loadComponent: planned,
    title: 'Experiments',
    data: { title: 'Experiments', purpose: 'Configure, start and follow experiment runs, and compare their results.' },
  },
  {
    path: 'scenarios',
    loadComponent: planned,
    title: 'Scenarios',
    data: { title: 'Scenarios', purpose: 'Browse the provider scenarios and create, duplicate or delete custom ones.' },
  },
  {
    path: 'strategies',
    loadComponent: planned,
    title: 'Strategies',
    data: { title: 'Strategies', purpose: 'What each acquisition strategy does, its parameters and when it stops.' },
  },
  { path: '**', redirectTo: '/accounts' },
];

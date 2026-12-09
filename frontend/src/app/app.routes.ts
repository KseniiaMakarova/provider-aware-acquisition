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
      return inject(Router).createUrlTree(session ? ['/assessments', session] : ['/overview']);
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
    loadComponent: () => import('./overview/overview-page').then((m) => m.OverviewPage),
    title: 'Overview',
  },
  {
    path: 'experiments',
    loadComponent: planned,
    title: 'Experiments',
    data: { title: 'Experiments', purpose: 'Configure, start and follow experiment runs, and compare their results.' },
  },
  {
    path: 'scenarios',
    loadComponent: () => import('./scenarios/scenarios-page').then((m) => m.ScenariosPage),
    title: 'Scenarios',
  },
  {
    path: 'scenarios/new',
    loadComponent: () => import('./scenarios/scenario-form-page').then((m) => m.ScenarioFormPage),
    title: 'New scenario',
  },
  {
    path: 'scenarios/:id',
    loadComponent: () => import('./scenarios/scenario-page').then((m) => m.ScenarioPage),
    title: 'Scenario',
  },
  {
    path: 'strategies',
    loadComponent: () => import('./strategies/strategies-page').then((m) => m.StrategiesPage),
    title: 'Strategies',
  },
  { path: '**', redirectTo: '/overview' },
];

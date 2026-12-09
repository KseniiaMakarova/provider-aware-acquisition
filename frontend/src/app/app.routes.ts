import { inject } from '@angular/core';
import { Router, Routes } from '@angular/router';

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
    loadComponent: () => import('./experiments/study-page').then((m) => m.StudyPage),
    title: 'Validation study',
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

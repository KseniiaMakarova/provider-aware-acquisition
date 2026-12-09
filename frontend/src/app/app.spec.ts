import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';

import { App, SECTIONS } from './app';
import { routes } from './app.routes';

@Component({ template: '' })
class Empty {}

const settle = () => new Promise((resolve) => setTimeout(resolve, 0));

describe('App', () => {
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([{ path: '**', component: Empty }])],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  async function shell(split: string): Promise<HTMLElement> {
    const fixture = TestBed.createComponent(App);
    http.expectOne((r) => r.url === '/api/v1/records').flush({ split, page: 0, size: 1, total: 4500, records: [] });
    await settle();
    await fixture.whenStable();
    return fixture.nativeElement;
  }

  it('shows every section in the navigation and no data warning during development', async () => {
    const fixture = TestBed.createComponent(App);
    http.expectOne((r) => r.url === '/api/v1/records').flush({ split: 'validation', page: 0, size: 1, total: 4500, records: [] });
    await settle();
    await fixture.whenStable();
    const element: HTMLElement = fixture.nativeElement;

    const links = Array.from(element.querySelectorAll('mat-nav-list a')).map((a) => a.textContent?.trim());
    expect(links).toEqual(SECTIONS.map((s) => s.label));
    expect(links).toEqual(['Overview', 'Accounts', 'Assessments', 'Experiments', 'Scenarios', 'Strategies']);
    expect(element.querySelector('[data-testid="final-evaluation"]')).toBeNull();
  });

  it('announces the final-evaluation mode on every page when the backend serves the test data', async () => {
    const element = await shell('test');
    expect(element.querySelector('[data-testid="final-evaluation"]')?.textContent).toContain('test data');
  });
});

describe('routes', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter(routes)] });
  });

  it('open the accounts by default and earlier session links as assessments', async () => {
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/');
    expect(router.url).toBe('/accounts');
    await router.navigateByUrl('/?session=s-7');
    expect(router.url).toBe('/assessments/s-7');
    await router.navigateByUrl('/no-such-page');
    expect(router.url).toBe('/accounts');
  });
});

import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';

import {
  AdvanceResponse,
  CreateScenarioRequest,
  CreateSessionRequest,
  ExperimentRunInfo,
  PolicyInfo,
  ProviderInfo,
  RecordsResponse,
  ScenarioInfo,
  ScenariosResponse,
  Session,
  SessionListResponse,
  SystemInfo,
} from './models';

const BASE = '/api/v1';

/** Calls the backend REST API. Every result comes from the backend; nothing is computed here. */
@Injectable({ providedIn: 'root' })
export class AcquisitionApi {
  private readonly http = inject(HttpClient);

  policies(): Observable<PolicyInfo[]> {
    return this.http.get<{ policies: PolicyInfo[] }>(`${BASE}/policies`).pipe(map((r) => r.policies));
  }

  scenarios(): Observable<ScenariosResponse> {
    return this.http.get<ScenariosResponse>(`${BASE}/scenarios`);
  }

  /** One scenario, also a deleted one (stored results keep referring to it). */
  scenario(id: string): Observable<ScenarioInfo> {
    return this.http.get<ScenarioInfo>(`${BASE}/scenarios/${encodeURIComponent(id)}`);
  }

  createScenario(request: CreateScenarioRequest): Observable<ScenarioInfo> {
    return this.http.post<ScenarioInfo>(`${BASE}/scenarios`, request);
  }

  /** Deletes a custom scenario: it can no longer be selected; stored assessments and runs keep their copy. */
  deleteScenario(id: string): Observable<void> {
    return this.http.delete<void>(`${BASE}/scenarios/${encodeURIComponent(id)}`);
  }

  /** The served split, record count and versions in use. */
  system(): Observable<SystemInfo> {
    return this.http.get<SystemInfo>(`${BASE}/system`);
  }

  /** Experiment runs, newest first. */
  experiments(limit: number): Observable<ExperimentRunInfo[]> {
    return this.http
      .get<{ experiments: ExperimentRunInfo[] }>(`${BASE}/experiments`, { params: { limit } })
      .pipe(map((r) => r.experiments));
  }

  /** Providers with the features they supply (the same in every scenario). */
  providers(): Observable<ProviderInfo[]> {
    return this.http
      .get<{ scenarioVersion: string; providers: ProviderInfo[] }>(`${BASE}/providers`)
      .pipe(map((r) => r.providers));
  }

  createSession(request: CreateSessionRequest): Observable<Session> {
    return this.http.post<Session>(`${BASE}/sessions`, request);
  }

  session(sessionId: string): Observable<Session> {
    return this.http.get<Session>(`${BASE}/sessions/${encodeURIComponent(sessionId)}`);
  }

  /** One decision of the session's policy: acquire one provider or stop. */
  advance(sessionId: string): Observable<AdvanceResponse> {
    return this.http.post<AdvanceResponse>(`${BASE}/sessions/${encodeURIComponent(sessionId)}/advance`, null);
  }

  /** One page of records of the served split, with their initial information only. */
  records(page: number, size: number, search = ''): Observable<RecordsResponse> {
    let params = new HttpParams().set('page', page).set('size', size);
    if (search.trim()) {
      params = params.set('search', search.trim());
    }
    return this.http.get<RecordsResponse>(`${BASE}/records`, { params });
  }

  /** Stored sessions, newest first. */
  sessions(page: number, size: number, filter: { policyId?: string; status?: string; recordId?: string; search?: string } = {}):
    Observable<SessionListResponse> {
    let params = new HttpParams().set('page', page).set('size', size);
    for (const [key, value] of Object.entries(filter)) {
      if (value) {
        params = params.set(key, value);
      }
    }
    return this.http.get<SessionListResponse>(`${BASE}/sessions`, { params });
  }
}

/** A readable message for a failed API call, using the backend's {error, message} body when present. */
export function errorMessage(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    if (error.status === 0) {
      return 'The backend cannot be reached. Is it running?';
    }
    const body = error.error as { error?: string; message?: string } | null;
    if (body && typeof body === 'object' && body.message) {
      return body.error ? `${body.error}: ${body.message}` : body.message;
    }
    return `The backend answered HTTP ${error.status}.`;
  }
  return error instanceof Error ? error.message : String(error);
}

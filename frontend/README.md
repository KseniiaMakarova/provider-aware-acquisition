# Frontend

Angular 22 application (standalone components, signals, no zone.js) with Angular Material, Vitest for
unit tests and Playwright for browser tests. Every section is loaded when it is first opened.

- **Shell:** navigation on the left (a menu on narrow screens). If the backend runs in final-evaluation mode
  (test data), a red banner says so on every page; during development there is no such banner.
- **Accounts:** the records of the served split, paged and searchable by ID, with their initial
  information only (credit limit, latest bill, latest payment); there is no risk column. "Start
  assessment" opens the choice of strategy and provider scenario, with the scenario's providers.
- **Assessment** (`/assessments/<id>`, reloadable): a business view first: the estimated probability of
  default (an experimental model output), providers acquired, calls, cost and simulated time; **Next
  step** and **Run to the end** (each request one decision); a timeline of the decisions in plain words;
  how the estimate changed; the providers with their characteristics and values only when acquired. A
  collapsed **Technical details** panel shows the latest decision with expected information gain, price
  and score, the backend's exact explanations, the configuration and the versions.
- **Overview** (the start page): the served data split, counts, how an assessment works, the ML service's
  model and reference versions, and the latest assessments and experiment runs.
- **Assessments:** stored assessments, newest first, searchable by account and filtered by strategy and
  status; deleted custom scenarios keep their name, marked as deleted.
- **Experiments** (read-only): the **validation study**, the study's eight stored runs shown as one study
  (recognized by run ID and configuration hash). Key findings in plain words, then in how many scenarios
  the selected adaptive strategy keeps quality, the cost saved and ROC-AUC with neutral providers, and the
  limitations: the scenarios where the quality-preservation criterion is not met, named with links. A scenario
  selector opens any scenario: the verdict, the four key strategies (selected adaptive, full acquisition,
  repayment first, uncertainty threshold 0.65), ROC-AUC against cost or simulated time (SVG chart; all 28
  configurations and their settings on request), a comparison table with paired differences from full
  acquisition, provider use and stop reasons; all metrics and single accounts in folded sections. Values
  come from the evaluator's stored results; scenarios are never combined. Raw run history (tuning,
  calibration, pilot and check runs) is not shown in the app: it stays in the database, the API and the
  study files. Runs are started through the API and scripts. The final test evaluation will be a separate
  study.- **Scenarios:** the catalog with custom scenarios first; details with derived values; create, duplicate and
  delete custom scenarios. **Strategies:** what each preset does, its parameters, budget and stop rule.

Links of the earlier single page (`?session=<id>`) open the assessment. All results come from the backend
API: the pages do not compute predictions, estimates or scores, and never receive values that have not
been acquired.
## Running

Prerequisite: Node.js 24.15 or newer (22.22.3 or newer and 26 or newer also work; tested with
24.22.0). From `frontend/`:

```bash
npm ci        # once, installs the exact versions from package-lock.json
npm start     # http://localhost:4200
```

The development server forwards requests under `/api` to the backend on http://localhost:8080
(`proxy.conf.json`), so the backend should be running as described in the
[main README](../README.md#running-locally).

Recent npm versions do not run dependency install scripts by default and print a warning about
`esbuild`, `lmdb` and a few others. They are optional native speed-ups; installing, building,
testing and the development server work without them.

## Other commands

| Command | Result |
|---|---|
| `npm test` | Unit tests (Vitest) |
| `npm run build` | Production build in `dist/frontend/browser` |
| `python ../scripts/test_stack.py e2e` | Browser tests (Playwright) against a throwaway copy of the application with its own empty database, deleted afterwards (`npm run e2e` runs them against a copy that is already running, http://localhost:14200 by default); once: `npx playwright install chromium` |

## Docker image

`Dockerfile` builds the application with Node.js and serves it with nginx. `nginx.conf` forwards
`/api` to the `backend` container and serves `index.html` for application routes. In
`../compose.yaml` the frontend is published on port 4200.

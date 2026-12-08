# 003 — Comparison strategies, budgets and policy configurations

**Status:** accepted, December 9, 2026
**Scope:** the strategies the adaptive policy is compared with, how budgets limit any strategy, and
how a policy's settings are stored. Exact semantics are given here because results are reported by
strategy, and names alone do not say what a strategy does. No strategy reads hidden values, labels
or the record ID. The test split was not used.

## Context

Until the MVP there were three strategies. Without budgets, `FIXED_ORDER` and `FULL_ACQUISITION`
acquired the same providers, so they were not a meaningful baseline pair, and the adaptive policy
could only be compared with "acquire everything". A fair comparison also needs strong simple
strategies, in particular one that acquires Repayment History first, because Repayment History
dominates (decision 001), and a way to compare strategies at the same resource use.

## Decision: budgets, the same for every strategy

A budget has three optional limits. It is enforced by the orchestrator **before** the policy
decides: a provider that could exceed a limit is not offered to the policy, so every strategy has
the same budget semantics.

| Limit | Counts | A provider fits if |
|---|---|---|
| `maxAttempts` | Calls attempted, including failed and timed-out calls | attempts so far + 1 ≤ limit |
| `maxCost` | Charged cost | cost so far + the provider's cost ≤ limit (cost is charged only on success, so this is a safe bound) |
| `maxSimulatedMs` | Simulated time | time so far + `min(latency + jitter, timeout)` ≤ limit (the longest time a call can be charged) |

When providers are still available and not attempted but none fits, the session stops with
`BUDGET_EXHAUSTED`; such providers have the status `OVER_BUDGET` in the decision details. Attempts
and successful acquisitions are always reported separately. The budget is stored with every
decision.

## Decision: strategies

All strategies use the same deployed model, provider execution and session lifecycle. Ties are
always broken by configuration order (Repayment, Billing, Payment).

| Family (version) | Rule | Stops |
|---|---|---|
| `ADAPTIVE` (`adaptive-v1`) | Highest positive `s·EIG − price` (decision 002) | No positive score, budget, nothing feasible |
| `FULL_ACQUISITION` (`full-acquisition-v1`) | Every feasible provider, configuration order (reference) | Nothing feasible, budget |
| `FIXED_ORDER` (`fixed-order-v1`) | Configuration order | Nothing feasible, budget |
| `STATIC_IMPORTANCE` (`static-importance-v1`) | Fixed order of importance: Repayment, Payment, Billing (Shapley values on the validation split, decision 001; file `config/policies/static-importance-v1.json`) | Nothing feasible, budget |
| `COST_FIRST` (`cost-first-v1`) | Lowest cost; ties: lower expected time | Nothing feasible, budget |
| `LATENCY_FIRST` (`latency-first-v1`) | Lowest expected charged time `E[min(latency + jitter, timeout)]`; ties: lower cost | Nothing feasible, budget |
| `RANDOM` (`random-v1`) | A random order of all providers, drawn once per session from the policy seed and a seed derived from the record and replicate (not from values, labels or provider outcomes) | Nothing feasible, budget |
| `SIMPLE_THRESHOLD` (`simple-threshold-v1`) | While the prediction is uncertain, `H(p) > h` (binary entropy in bits), the next provider of the static importance order | `CONFIDENT_ENOUGH` when `H(p) ≤ h`; nothing feasible, budget |
| `INITIAL_ONLY` (`initial-only-v1`) | Never acquires (lower reference) | `INITIAL_INFORMATION_ONLY` at once |

"Nothing feasible" is `ALL_PROVIDERS_ACQUIRED` or `NO_FEASIBLE_PROVIDERS` as before.

**Presets** (`GET /api/v1/policies`): one per family with its default parameters and no budget,
plus `REPAYMENT_FIRST` = `STATIC_IMPORTANCE` with `maxAttempts = 1`: one call to the most important
available provider (Repayment History unless it is unavailable), then stop. A session may change a
preset's parameters and budget.

`SIMPLE_THRESHOLD` is included because it is the obvious rival of the adaptive policy that uses no
value estimate: decision 001 showed that records that are uncertain at the start gain most from
acquisition. Its default `h = 0.7` bits is provisional and is swept on the validation split; if it
turns out to behave like another strategy, that is reported rather than hidden.

## Decision: stored policy configurations

A session stores its complete policy configuration: family, version, every parameter (defaults
filled in from the versioned files) and the budget. A stored session therefore never depends on
presets or files as they are later. Each configuration has a stable **key** (family, version,
parameters, budget; not the preset name), for example
`STATIC_IMPORTANCE@static-importance-v1[order=(REPAYMENT_HISTORY|PAYMENT_HISTORY|BILLING_HISTORY),maxAttempts=1]`,
which experiment results will be grouped by. Sessions stored before this change run with the
preset named by their policy ID, as before.

## How the strategies are used in the experiments

Several strategies differ only in their order, so with some budgets or scenarios they behave
identically. The evaluation reports what a configuration does, not only its name:

- **`FIXED_ORDER` and `FULL_ACQUISITION` are the same acquisition logic** (configuration order).
  With the same budget they behave identically. `FULL_ACQUISITION` without a budget is the
  reference; `FIXED_ORDER` is reported only as budgeted operating points (for example "configuration
  order, at most 1 or 2 calls"), and the difference to full acquisition is described as the effect of
  the budget, not of a different algorithm. `FIXED_ORDER` without a budget is not reported as a
  separate baseline.
- **`FIXED_ORDER` and `STATIC_IMPORTANCE`** differ only in the second and third provider (Billing
  vs Payment); with a one-call budget and Repayment History available they behave identically.
- **`COST_FIRST` and `LATENCY_FIRST`** can only differ from the fixed orders when (a) a budget stops
  them before every provider is acquired and (b) the scenario gives the providers different costs or
  expected times. In the neutral scenario all providers tie and both fall back to configuration
  order, which is `FIXED_ORDER`. They are therefore evaluated at budgeted operating points (attempt,
  cost and time budgets) in scenarios where costs or times differ.
- **Equal behavior is detected, not assumed.** For every scenario, the analysis compares the provider
  sequences of all configurations record by record; configurations that behave identically on every
  record are reported as one group (with all their names), so no comparison counts the same behavior
  twice.

## Consequences

- With a budget, `FIXED_ORDER` acquires less than full acquisition; without one they acquire the
  same providers (kept unchanged for earlier sessions).
- Strategies can be compared at the same attempt, cost or time budget, and the adaptive policy can
  run under the same budgets.
- The choice of strategy variants and operating points for the experiments is part of the Phase 4
  protocol; the defaults here are not tuned.

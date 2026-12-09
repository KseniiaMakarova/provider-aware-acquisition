import { ProviderCharacteristics, ProviderInfo, Session } from '../api/models';
import { providerLabel, stopReasonLabel } from './labels';

/** A provider of the session's scenario, with its values only if it was acquired. */
export interface ProviderGroupView {
  provider: ProviderCharacteristics;
  features: string[];
  status: 'ACQUIRED' | 'FAILED' | 'UNAVAILABLE' | 'NOT_ACQUIRED';
  failure: string | null;
  values: Record<string, number> | null;
}

/** One line of the decision timeline, in plain language. */
export interface TimelineEntry {
  kind: 'call' | 'stop';
  title: string;
  /** The reason in plain words. */
  detail: string;
  /** The backend's exact explanation (shown with the technical details). */
  technical: string;
  outcome: 'success' | 'failure' | 'timeout' | 'stop';
  /** The estimated probability after a successful call, if any. */
  estimate: number | null;
}

/** Strategies that weigh estimated information against a price explain themselves in bits; say it plainly. */
const PLAIN_CALL = 'It was expected to tell the most about the risk for its price.';
const PLAIN_STOP = 'No remaining provider was expected to be worth its price.';

/** Features observed from the start: the observed mask minus every provider group. */
export function initialFeatures(session: Session, providers: ProviderInfo[]): string[] {
  const providerFeatures = new Set(providers.flatMap((p) => p.suppliedFeatures));
  return session.observedMask.filter((f) => !providerFeatures.has(f));
}

export function providerGroups(session: Session, providers: ProviderInfo[]): ProviderGroupView[] {
  return session.providers.map((provider) => {
    const features = providers.find((p) => p.id === provider.id)?.suppliedFeatures ?? [];
    const failedStep = session.steps.find((s) => s.providerId === provider.id && s.status === 'FAILED');
    const acquired = session.acquiredProviders.includes(provider.id);
    const values = acquired ? Object.fromEntries(features.map((f) => [f, session.observedFeatures[f]])) : null;
    return {
      provider,
      features,
      values,
      failure: failedStep?.failureReason ?? null,
      status: acquired ? 'ACQUIRED' : failedStep ? 'FAILED' : provider.available ? 'NOT_ACQUIRED' : 'UNAVAILABLE',
    };
  });
}

/** Each prediction with the provider whose information it followed. */
export function predictionRows(session: Session): { sequenceNumber: number; probability: number; after: string }[] {
  return session.predictions.map((p) => {
    const step = session.steps.find((s) => s.predictionSequenceNumber === p.sequenceNumber);
    return {
      sequenceNumber: p.sequenceNumber,
      probability: p.probability,
      after: step ? providerLabel(step.providerId) : 'Initial information',
    };
  });
}

export function timeline(session: Session): TimelineEntry[] {
  const entries: TimelineEntry[] = session.steps.map((step) => ({
    kind: 'call',
    title: `${providerLabel(step.providerId)} was requested`,
    detail: step.decisionDetails?.estimation ? PLAIN_CALL : step.decisionReason,
    technical: step.decisionReason,
    outcome: step.status === 'SUCCESS' ? 'success' : step.failureType === 'TIMEOUT' ? 'timeout' : 'failure',
    estimate:
      step.predictionSequenceNumber === null
        ? null
        : (session.predictions.find((p) => p.sequenceNumber === step.predictionSequenceNumber)?.probability ?? null),
  }));
  if (session.stopReason) {
    const estimated = session.stopReason === 'INSUFFICIENT_EXPECTED_BENEFIT';
    entries.push({
      kind: 'stop',
      title: `Stopped: ${stopReasonLabel(session.stopReason)}`,
      detail: estimated ? PLAIN_STOP : (session.stopExplanation ?? ''),
      technical: session.stopExplanation ?? '',
      outcome: 'stop',
      estimate: null,
    });
  }
  return entries;
}

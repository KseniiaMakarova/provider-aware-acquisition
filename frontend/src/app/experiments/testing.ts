import { RunPolicy } from '../api/models';

/** A run policy for tests: unbudgeted full acquisition unless overridden. */
export function policy(index: number, overrides: Partial<RunPolicy>): RunPolicy {
  return {
    index,
    presetId: null,
    family: 'FULL_ACQUISITION',
    version: 'v1',
    parameters: {},
    budget: null,
    key: `key-${index}`,
    ...overrides,
  };
}

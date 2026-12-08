package edu.auk.acquisition.provider;

import edu.auk.acquisition.scenario.ProviderScenario;

/**
 * What a provider needs for one call: the key of the record being acquired, the session's
 * scenario and the replicate of the simulated outcomes. Simulated providers use the scenario and
 * the replicate to simulate their latency and failures.
 *
 * @param replicate 0 for interactive sessions; experiment runs use 1, 2, ... for repeated stochastic trials
 */
public record ProviderRequest(String recordId, ProviderScenario scenario, int replicate) {

	public ProviderRequest {
		if (replicate < 0) {
			throw new IllegalArgumentException("replicate must be zero or positive");
		}
	}

	/** A request for replicate 0. */
	public ProviderRequest(String recordId, ProviderScenario scenario) {
		this(recordId, scenario, 0);
	}

}

package edu.auk.acquisition.session;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import edu.auk.acquisition.feature.ObservedFeatures;
import edu.auk.acquisition.policy.DecisionDetails;
import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.scenario.ProviderScenario;

/**
 * Current state of one acquisition session. Holds only what has been observed: the initial
 * features plus the groups of successfully acquired providers (FR-5).
 *
 * @param scenario               snapshot of the scenario the session runs with; {@code null} for sessions
 *                               stored before snapshots were kept
 * @param stopExplanation        why the policy stopped, in words; {@code null} while active
 * @param stopDecision           the details of the stop decision; {@code null} while active
 * @param accumulatedSimulatedMs sum of simulated provider latencies (virtual time)
 * @param executionMs            real processing time spent in the backend
 * @param replicate              replicate of the simulated provider outcomes; 0 for interactive sessions
 * @param policyConfig           the complete policy configuration (family, version, parameters, budget);
 *                               {@code null} for sessions stored before configurations were kept
 */
public record AcquisitionSession(UUID id, String recordId, String datasetSplit, String accessMode, String policyId,
		String scenarioVersion, ProviderScenario scenario, String featureConfigVersion, String modelVersion,
		SessionStatus status, String stopReason, String stopExplanation, DecisionDetails stopDecision,
		ObservedFeatures observed, BigDecimal totalCost, long accumulatedSimulatedMs, long executionMs, Instant createdAt,
		Instant updatedAt, int replicate, PolicyConfiguration policyConfig) {

	public AcquisitionSession {
		if (replicate < 0) {
			throw new IllegalArgumentException("replicate must be zero or positive");
		}
	}

	/** A session with replicate 0 and no stored policy configuration. */
	public AcquisitionSession(UUID id, String recordId, String datasetSplit, String accessMode, String policyId,
			String scenarioVersion, ProviderScenario scenario, String featureConfigVersion, String modelVersion,
			SessionStatus status, String stopReason, String stopExplanation, DecisionDetails stopDecision,
			ObservedFeatures observed, BigDecimal totalCost, long accumulatedSimulatedMs, long executionMs,
			Instant createdAt, Instant updatedAt) {
		this(id, recordId, datasetSplit, accessMode, policyId, scenarioVersion, scenario, featureConfigVersion,
				modelVersion, status, stopReason, stopExplanation, stopDecision, observed, totalCost,
				accumulatedSimulatedMs, executionMs, createdAt, updatedAt, 0, null);
	}

	/** Successfully acquired providers, in feature-configuration order. */
	public List<String> acquiredProviders(List<String> providerOrder) {
		return providerOrder.stream().filter(observed.acquiredProviders()::contains).toList();
	}

}

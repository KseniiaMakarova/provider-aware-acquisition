package edu.auk.acquisition.session;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One line of the session list: what was assessed, how, and the outcome so far. No feature values.
 *
 * @param policyKey          key of the stored policy configuration, or {@code null} for sessions stored before configurations
 * @param initialProbability prediction from the initial information
 * @param latestProbability  latest prediction
 * @param steps              provider calls attempted
 * @param acquiredProviders  providers whose features were acquired
 */
public record SessionSummary(UUID id, String recordId, String policyId, String policyKey, String scenarioVersion,
		String status, String stopReason, double initialProbability, double latestProbability, int steps,
		int acquiredProviders, BigDecimal totalCost, long accumulatedSimulatedMs, Instant createdAt, Instant updatedAt) {

	/** Optional filters; {@code null} matches everything. */
	public record Filter(String policyId, String scenarioId, String status, String recordId) {

		public static final Filter ALL = new Filter(null, null, null, null);

	}

}

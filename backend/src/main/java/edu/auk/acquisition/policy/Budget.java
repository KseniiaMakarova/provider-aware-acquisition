package edu.auk.acquisition.policy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;

import edu.auk.acquisition.provider.ProviderMetadata;

/**
 * Limits on what one session may spend, the same for every policy. They are enforced by the
 * orchestrator before the policy decides: a provider that could exceed a limit is not offered to
 * the policy, and when providers remain but none fits, the session stops with
 * {@link StopReason#BUDGET_EXHAUSTED}. Every limit is optional ({@code null} = no limit).
 *
 * @param maxAttempts    provider calls attempted, including failed and timed-out calls
 * @param maxCost        total charged cost; a provider fits if the total plus its cost stays within the
 *                       limit (cost is charged only on success, so this is a safe bound)
 * @param maxSimulatedMs accumulated simulated time; a provider fits if the time so far plus its
 *                       longest possible charged time, {@code min(latency + jitter, timeout)}, stays within the limit
 */
public record Budget(Integer maxAttempts, BigDecimal maxCost, Long maxSimulatedMs) {

	public static final Budget NONE = new Budget(null, null, null);

	public Budget {
		if (maxCost != null) {
			BigDecimal plain = maxCost.stripTrailingZeros();
			maxCost = plain.scale() < 1 ? plain.setScale(1) : plain;
		}
	}

	/** Budgets that are absent or have no limit at all are the same. */
	public static Budget orNone(Budget budget) {
		return budget == null ? NONE : budget;
	}

	@JsonIgnore
	public boolean unlimited() {
		return maxAttempts == null && maxCost == null && maxSimulatedMs == null;
	}

	/** Everything wrong with the limits; empty if they are valid. */
	public List<String> problems() {
		List<String> problems = new ArrayList<>();
		if (maxAttempts != null && (maxAttempts < 0 || maxAttempts > 1000)) {
			problems.add("budget.maxAttempts: must be between 0 and 1000");
		}
		if (maxCost != null && (maxCost.signum() < 0 || maxCost.compareTo(new BigDecimal("1000000000")) > 0)) {
			problems.add("budget.maxCost: must be between 0 and 1000000000");
		}
		if (maxSimulatedMs != null && (maxSimulatedMs < 0 || maxSimulatedMs > 86_400_000L)) {
			problems.add("budget.maxSimulatedMs: must be between 0 and 86400000");
		}
		return problems;
	}

	/**
	 * Whether one more call of the provider fits the budget.
	 *
	 * @param attempts    calls attempted so far in the session
	 * @param totalCost   cost charged so far
	 * @param simulatedMs simulated time accumulated so far
	 */
	public boolean allows(ProviderMetadata provider, int attempts, BigDecimal totalCost, long simulatedMs) {
		if (maxAttempts != null && attempts + 1 > maxAttempts) {
			return false;
		}
		if (maxCost != null && totalCost.add(provider.cost()).compareTo(maxCost) > 0) {
			return false;
		}
		return maxSimulatedMs == null || simulatedMs + worstCaseChargedMs(provider) <= maxSimulatedMs;
	}

	/** The longest simulated time one call can be charged: its longest duration, or the timeout if shorter. */
	public static long worstCaseChargedMs(ProviderMetadata provider) {
		long longest = provider.latencyMs() + provider.latencyJitterMs();
		return provider.timeoutMs() == null ? longest : Math.min(longest, provider.timeoutMs());
	}

}

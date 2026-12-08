package edu.auk.acquisition.policy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import edu.auk.acquisition.feature.ObservedFeatures;
import edu.auk.acquisition.prediction.ValueEstimate;
import edu.auk.acquisition.provider.ProviderMetadata;

/**
 * Everything a policy may know when deciding. It deliberately contains no record identifier,
 * hidden values, label or data access: only the observed state, the current prediction, public
 * provider metadata and, for policies that ask for it, the value estimate made from the observed
 * state.
 *
 * @param observed            observed values with their explicit mask
 * @param probability         latest predicted probability of default
 * @param providers           all configured providers with their scenario characteristics, in configuration order
 * @param feasibleProviders   available providers not yet attempted that fit the budget, in configuration order
 * @param attemptedProviders  providers already attempted, successfully or not
 * @param valueEstimate       estimates for the feasible providers, or {@code null} if the policy needs none
 *                            or no provider is feasible
 * @param budget              the session's limits ({@link Budget#NONE} for none)
 * @param overBudgetProviders available providers not yet attempted that the budget no longer allows
 * @param randomSeed          seed for policies that randomize, derived from the session's record and
 *                            replicate so it is the same for every policy; it gives no access to any data
 */
public record AcquisitionContext(ObservedFeatures observed, double probability, List<ProviderMetadata> providers,
		List<ProviderMetadata> feasibleProviders, List<String> attemptedProviders, BigDecimal totalCost,
		long accumulatedSimulatedMs, ValueEstimate valueEstimate, Budget budget,
		List<ProviderMetadata> overBudgetProviders, long randomSeed) {

	public AcquisitionContext {
		providers = List.copyOf(providers);
		feasibleProviders = List.copyOf(feasibleProviders);
		attemptedProviders = List.copyOf(attemptedProviders);
		budget = Budget.orNone(budget);
		overBudgetProviders = List.copyOf(overBudgetProviders);
	}

	/** A context without budget limits and with random seed 0. */
	public AcquisitionContext(ObservedFeatures observed, double probability, List<ProviderMetadata> providers,
			List<ProviderMetadata> feasibleProviders, List<String> attemptedProviders, BigDecimal totalCost,
			long accumulatedSimulatedMs, ValueEstimate valueEstimate) {
		this(observed, probability, providers, feasibleProviders, attemptedProviders, totalCost,
				accumulatedSimulatedMs, valueEstimate, Budget.NONE, List.of(), 0);
	}

	public Set<String> acquiredProviders() {
		return observed.acquiredProviders();
	}

	/** All configured provider IDs, in configuration order. */
	public List<String> configuredProviders() {
		return providers.stream().map(ProviderMetadata::id).toList();
	}

	public Optional<ValueEstimate> estimate() {
		return Optional.ofNullable(valueEstimate);
	}

	public boolean overBudget(String providerId) {
		return overBudgetProviders.stream().anyMatch(p -> p.id().equals(providerId));
	}

}

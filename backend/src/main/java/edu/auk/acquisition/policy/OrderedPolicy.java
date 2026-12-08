package edu.auk.acquisition.policy;

import java.util.List;

import edu.auk.acquisition.provider.ProviderMetadata;

/**
 * A policy that ranks the feasible providers by a rule that does not depend on the record's
 * values and acquires the first one; it stops only when no provider is feasible (or the budget
 * allows none). Ties are always broken by configuration order, so every decision is
 * reproducible.
 */
abstract class OrderedPolicy implements AcquisitionPolicy {

	/** The feasible providers of the context, most preferred first. */
	abstract List<ProviderMetadata> rank(AcquisitionContext context);

	/** Why the first provider of the ranking is chosen, in words. */
	abstract String reason(ProviderMetadata selected, AcquisitionContext context);

	@Override
	public AcquisitionDecision selectNext(AcquisitionContext context) {
		List<ProviderMetadata> ranked = rank(context);
		if (ranked.isEmpty()) {
			return FeasibilityStop.of(context, action -> details(context, action, null));
		}
		ProviderMetadata next = ranked.getFirst();
		return new AcquisitionDecision.Acquire(next.id(), reason(next, context),
				details(context, DecisionDetails.ACQUIRE, next.id()));
	}

	DecisionDetails details(AcquisitionContext context, String action, String selected) {
		return new DecisionDetails(id(), version(), parameters(), action, null,
				DecisionDetails.unevaluated(context, selected));
	}

	/** Position of a provider in configuration order, the final tie-breaker. */
	static int configurationIndex(AcquisitionContext context, String providerId) {
		return context.configuredProviders().indexOf(providerId);
	}

}

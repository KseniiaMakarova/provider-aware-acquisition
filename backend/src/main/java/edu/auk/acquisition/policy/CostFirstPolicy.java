package edu.auk.acquisition.policy;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import edu.auk.acquisition.provider.ProviderMetadata;

/**
 * Queries the cheapest feasible provider first (configured cost in the session's scenario). Ties:
 * lower expected time, then configuration order.
 */
public class CostFirstPolicy extends OrderedPolicy {

	public static final String ID = "COST_FIRST";

	static final String VERSION = "cost-first-v1";

	@Override
	public String id() {
		return ID;
	}

	@Override
	public String version() {
		return VERSION;
	}

	@Override
	public String description() {
		return "Queries the cheapest feasible provider first (ties: lower expected time, then configuration order)";
	}

	@Override
	List<ProviderMetadata> rank(AcquisitionContext context) {
		return context.feasibleProviders()
			.stream()
			.sorted(Comparator.comparing(ProviderMetadata::cost)
				.thenComparingDouble(ProviderMetadata::expectedLatencyMs)
				.thenComparingInt(p -> configurationIndex(context, p.id())))
			.toList();
	}

	@Override
	String reason(ProviderMetadata selected, AcquisitionContext context) {
		return String.format(Locale.ROOT, "%s is the cheapest feasible provider (cost %s)", selected.id(),
				selected.cost().toPlainString());
	}

}

package edu.auk.acquisition.policy;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import edu.auk.acquisition.provider.ProviderMetadata;

/**
 * Queries the fastest feasible provider first: the lowest expected simulated time of a call,
 * {@code E[min(latency + jitter, timeout)]}, in the session's scenario. Ties: lower cost, then
 * configuration order.
 */
public class LatencyFirstPolicy extends OrderedPolicy {

	public static final String ID = "LATENCY_FIRST";

	static final String VERSION = "latency-first-v1";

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
		return "Queries the feasible provider with the lowest expected time first (ties: lower cost, then"
				+ " configuration order)";
	}

	@Override
	List<ProviderMetadata> rank(AcquisitionContext context) {
		return context.feasibleProviders()
			.stream()
			.sorted(Comparator.comparingDouble(ProviderMetadata::expectedLatencyMs)
				.thenComparing(ProviderMetadata::cost)
				.thenComparingInt(p -> configurationIndex(context, p.id())))
			.toList();
	}

	@Override
	String reason(ProviderMetadata selected, AcquisitionContext context) {
		return String.format(Locale.ROOT, "%s has the lowest expected time of the feasible providers (%.0f ms)",
				selected.id(), selected.expectedLatencyMs());
	}

}

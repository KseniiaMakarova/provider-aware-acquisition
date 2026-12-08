package edu.auk.acquisition.policy;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import edu.auk.acquisition.provider.ProviderMetadata;

/**
 * Queries providers in one fixed order of importance, derived offline from validation results
 * and the same for every record (Repayment History, Payment History, Billing History). With a
 * one-call budget it is the repayment-first baseline: it calls the most important available
 * provider and stops.
 */
public class StaticImportancePolicy extends OrderedPolicy {

	public static final String ID = "STATIC_IMPORTANCE";

	private final StaticImportanceSettings settings;

	public StaticImportancePolicy(StaticImportanceSettings settings) {
		this.settings = settings;
	}

	@Override
	public String id() {
		return ID;
	}

	@Override
	public String version() {
		return settings.version();
	}

	@Override
	public String description() {
		return "Queries providers in one fixed order of importance " + settings.order()
				+ " (from validation results), skipping unavailable and attempted providers";
	}

	@Override
	public Map<String, Object> parameters() {
		Map<String, Object> parameters = new LinkedHashMap<>();
		parameters.put("order", settings.order());
		return parameters;
	}

	@Override
	List<ProviderMetadata> rank(AcquisitionContext context) {
		return context.feasibleProviders()
			.stream()
			.sorted(Comparator.comparingInt(p -> settings.order().indexOf(p.id())))
			.toList();
	}

	@Override
	String reason(ProviderMetadata selected, AcquisitionContext context) {
		return selected.id() + " is the most important feasible provider in the fixed order " + settings.order();
	}

}

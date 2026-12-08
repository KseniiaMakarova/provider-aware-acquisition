package edu.auk.acquisition.policy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import edu.auk.acquisition.provider.ProviderMetadata;

/**
 * Queries providers in a random order that is drawn once per session from the policy's seed and
 * the session's random seed (record and replicate), so it is reproducible and independent of the
 * record's values, the label and the simulated provider outcomes.
 */
public class RandomPolicy extends OrderedPolicy {

	public static final String ID = "RANDOM";

	static final String VERSION = "random-v1";

	private final long seed;

	public RandomPolicy(long seed) {
		this.seed = seed;
	}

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
		return "Queries providers in a reproducible random order, drawn once per session (seed " + seed + ")";
	}

	@Override
	public Map<String, Object> parameters() {
		Map<String, Object> parameters = new LinkedHashMap<>();
		parameters.put("seed", seed);
		return parameters;
	}

	/** The session's provider order: a shuffle of the configured providers. */
	List<String> order(AcquisitionContext context) {
		List<String> order = new ArrayList<>(context.configuredProviders());
		Collections.shuffle(order, new SplittableRandom(seed * 0xD1B54A32D192ED03L ^ context.randomSeed()));
		return order;
	}

	@Override
	List<ProviderMetadata> rank(AcquisitionContext context) {
		List<String> order = order(context);
		return context.feasibleProviders().stream().sorted(Comparator.comparingInt(p -> order.indexOf(p.id()))).toList();
	}

	@Override
	String reason(ProviderMetadata selected, AcquisitionContext context) {
		return selected.id() + " is next in this session's random order " + order(context);
	}

}

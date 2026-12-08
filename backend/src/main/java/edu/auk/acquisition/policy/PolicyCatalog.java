package edu.auk.acquisition.policy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import edu.auk.acquisition.feature.FeatureConfiguration;
import edu.auk.acquisition.policy.PolicyExceptions.InvalidPolicyException;
import edu.auk.acquisition.policy.PolicyExceptions.UnknownPolicyException;

/**
 * The acquisition policies: policy families with their parameters, named presets, and the
 * construction of a policy from a stored {@link PolicyConfiguration}.
 *
 * <p>A configuration holds every parameter explicitly (defaults filled in from the versioned
 * files under {@code config/policies}), so a stored session or experiment never depends on the
 * files as they are later.
 */
public class PolicyCatalog {

	public static final String ADAPTIVE = AdaptivePolicy.ID;
	public static final String FULL_ACQUISITION = FullAcquisitionPolicy.ID;
	public static final String FIXED_ORDER = FixedOrderPolicy.ID;
	public static final String STATIC_IMPORTANCE = StaticImportancePolicy.ID;
	public static final String COST_FIRST = CostFirstPolicy.ID;
	public static final String LATENCY_FIRST = LatencyFirstPolicy.ID;
	public static final String RANDOM = RandomPolicy.ID;
	public static final String SIMPLE_THRESHOLD = SimpleThresholdPolicy.ID;
	public static final String INITIAL_ONLY = InitialOnlyPolicy.ID;

	/** Preset of the static importance policy with a one-call budget. */
	public static final String REPAYMENT_FIRST = "REPAYMENT_FIRST";

	public static final List<String> FAMILIES = List.of(ADAPTIVE, FULL_ACQUISITION, FIXED_ORDER, STATIC_IMPORTANCE,
			COST_FIRST, LATENCY_FIRST, RANDOM, SIMPLE_THRESHOLD, INITIAL_ONLY);

	/** Provisional default of {@link SimpleThresholdPolicy}; to be swept on the validation split. */
	public static final double DEFAULT_ENTROPY_THRESHOLD_BITS = 0.7;

	public static final long DEFAULT_RANDOM_SEED = 1;

	/** A named configuration offered to users. */
	public record PolicyPreset(String id, String description, PolicyConfiguration configuration) {
	}

	private final FeatureConfiguration config;
	private final AdaptivePolicySettings adaptive;
	private final StaticImportanceSettings importance;
	private final Map<String, PolicyPreset> presets = new LinkedHashMap<>();

	public PolicyCatalog(FeatureConfiguration config, AdaptivePolicySettings adaptive,
			StaticImportanceSettings importance) {
		this.config = config;
		this.adaptive = adaptive;
		this.importance = importance;
		for (String family : List.of(ADAPTIVE, FIXED_ORDER, FULL_ACQUISITION, STATIC_IMPORTANCE)) {
			addFamilyPreset(family);
		}
		addPreset(REPAYMENT_FIRST, STATIC_IMPORTANCE, new Budget(1, null, null),
				"Repayment-first baseline: one call to the most important available provider of the fixed order"
						+ " (Repayment History unless it is unavailable), then stop");
		for (String family : List.of(COST_FIRST, LATENCY_FIRST, RANDOM, SIMPLE_THRESHOLD, INITIAL_ONLY)) {
			addFamilyPreset(family);
		}
	}

	/** A preset named after its family, with default parameters and no budget. */
	private void addFamilyPreset(String family) {
		PolicyConfiguration configuration = configureFamily(family, Map.of(), Budget.NONE).withPreset(family);
		presets.put(family, new PolicyPreset(family, policy(configuration).description(), configuration));
	}

	private void addPreset(String id, String family, Budget budget, String description) {
		presets.put(id, new PolicyPreset(id, description, configureFamily(family, Map.of(), budget).withPreset(id)));
	}

	public List<PolicyPreset> presets() {
		return List.copyOf(presets.values());
	}

	public Optional<PolicyPreset> preset(String id) {
		return Optional.ofNullable(presets.get(id));
	}

	public Set<String> presetIds() {
		return new TreeSet<>(presets.keySet());
	}

	/**
	 * A preset, optionally with some parameters changed and another budget.
	 *
	 * @param parameters parameters to change, or {@code null}
	 * @param budget     the budget to use instead of the preset's, or {@code null} to keep it
	 * @throws UnknownPolicyException if there is no such preset
	 * @throws InvalidPolicyException listing every invalid parameter or limit
	 */
	public PolicyConfiguration configure(String presetId, Map<String, Object> parameters, Budget budget) {
		PolicyPreset preset = preset(presetId).orElseThrow(() -> new UnknownPolicyException(presetId, presetIds()));
		PolicyConfiguration base = preset.configuration();
		Map<String, Object> merged = new LinkedHashMap<>(base.parameters());
		if (parameters != null) {
			merged.putAll(parameters);
		}
		return configureFamily(base.family(), merged, budget == null ? base.budget() : budget).withPreset(presetId);
	}

	/**
	 * A configuration of a policy family; missing parameters take their defaults.
	 *
	 * @throws UnknownPolicyException if there is no such family
	 * @throws InvalidPolicyException listing every invalid parameter or limit
	 */
	public PolicyConfiguration configureFamily(String family, Map<String, Object> parameters, Budget budget) {
		if (!FAMILIES.contains(family)) {
			throw new UnknownPolicyException(family, FAMILIES);
		}
		Map<String, Object> given = parameters == null ? Map.of() : parameters;
		List<String> problems = new ArrayList<>();
		Map<String, Object> resolved = new LinkedHashMap<>();
		Params p = new Params(given, resolved, problems);
		switch (family) {
			case ADAPTIVE -> {
				p.integer("sampleSize", adaptive.sampleSize(), 1, 1000);
				p.number("costWeightBitsPerUnit", adaptive.costWeightBitsPerUnit(), 0, 100);
				p.number("latencyWeightBitsPerSecond", adaptive.latencyWeightBitsPerSecond(), 0, 100);
			}
			case FIXED_ORDER -> p.order("order", config.providerIds());
			case STATIC_IMPORTANCE -> p.order("order", importance.order());
			case RANDOM -> p.longInteger("seed", DEFAULT_RANDOM_SEED);
			case SIMPLE_THRESHOLD -> {
				p.number("entropyThresholdBits", DEFAULT_ENTROPY_THRESHOLD_BITS, 0, 1);
				p.order("order", importance.order());
			}
			default -> {
			}
		}
		new TreeSet<>(given.keySet()).stream()
			.filter(k -> !resolved.containsKey(k))
			.forEach(k -> problems.add("parameters." + k + ": not a parameter of " + family));
		Budget limits = Budget.orNone(budget);
		problems.addAll(limits.problems());
		if (!problems.isEmpty()) {
			throw new InvalidPolicyException(problems);
		}
		return new PolicyConfiguration(null, family, versionOf(family), resolved, limits);
	}

	private String versionOf(String family) {
		return switch (family) {
			case ADAPTIVE -> adaptive.version();
			case STATIC_IMPORTANCE -> importance.version();
			case FULL_ACQUISITION -> FullAcquisitionPolicy.VERSION;
			case FIXED_ORDER -> FixedOrderPolicy.VERSION;
			case COST_FIRST -> CostFirstPolicy.VERSION;
			case LATENCY_FIRST -> LatencyFirstPolicy.VERSION;
			case RANDOM -> RandomPolicy.VERSION;
			case SIMPLE_THRESHOLD -> SimpleThresholdPolicy.VERSION;
			case INITIAL_ONLY -> InitialOnlyPolicy.VERSION;
			default -> throw new UnknownPolicyException(family, FAMILIES);
		};
	}

	/** Builds the policy a configuration describes. Policies are stateless, so this is cheap. */
	public AcquisitionPolicy policy(PolicyConfiguration c) {
		Map<String, Object> p = c.parameters();
		return switch (c.family()) {
			case ADAPTIVE -> new AdaptivePolicy(new AdaptivePolicySettings(c.version(), adaptive.description(),
					((Number) p.get("sampleSize")).intValue(), ((Number) p.get("costWeightBitsPerUnit")).doubleValue(),
					((Number) p.get("latencyWeightBitsPerSecond")).doubleValue()));
			case FULL_ACQUISITION -> new FullAcquisitionPolicy();
			case FIXED_ORDER -> new FixedOrderPolicy(order(p));
			case STATIC_IMPORTANCE -> new StaticImportancePolicy(importance(c.version(), order(p)));
			case COST_FIRST -> new CostFirstPolicy();
			case LATENCY_FIRST -> new LatencyFirstPolicy();
			case RANDOM -> new RandomPolicy(((Number) p.get("seed")).longValue());
			case SIMPLE_THRESHOLD -> new SimpleThresholdPolicy(((Number) p.get("entropyThresholdBits")).doubleValue(),
					importance(importance.version(), order(p)));
			case INITIAL_ONLY -> new InitialOnlyPolicy();
			default -> throw new UnknownPolicyException(c.family(), FAMILIES);
		};
	}

	/**
	 * The configuration a stored session runs with: its own snapshot, or, for sessions stored
	 * before snapshots were kept, the preset with the stored policy ID.
	 */
	public PolicyConfiguration forSession(String policyId, PolicyConfiguration stored) {
		return stored != null ? stored : configure(policyId, null, null);
	}

	private StaticImportanceSettings importance(String version, List<String> order) {
		return new StaticImportanceSettings(version, importance.description(), order, importance.source());
	}

	@SuppressWarnings("unchecked")
	private static List<String> order(Map<String, Object> parameters) {
		return List.copyOf((List<String>) parameters.get("order"));
	}

	/** Reads, checks and records the parameters of one family. */
	private final class Params {

		private final Map<String, Object> given;
		private final Map<String, Object> resolved;
		private final List<String> problems;

		Params(Map<String, Object> given, Map<String, Object> resolved, List<String> problems) {
			this.given = given;
			this.resolved = resolved;
			this.problems = problems;
		}

		void integer(String name, int fallback, int min, int max) {
			Object value = given.getOrDefault(name, fallback);
			if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue()) && n.doubleValue() >= min
					&& n.doubleValue() <= max) {
				resolved.put(name, n.intValue());
			}
			else {
				problems.add("parameters." + name + ": must be a whole number between " + min + " and " + max);
				resolved.put(name, fallback);
			}
		}

		void longInteger(String name, long fallback) {
			Object value = given.getOrDefault(name, fallback);
			if ((value instanceof Long || value instanceof Integer || value instanceof Short)) {
				resolved.put(name, ((Number) value).longValue());
			}
			else {
				problems.add("parameters." + name + ": must be a whole number");
				resolved.put(name, fallback);
			}
		}

		void number(String name, double fallback, double min, double max) {
			Object value = given.getOrDefault(name, fallback);
			if (value instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= min
					&& n.doubleValue() <= max) {
				resolved.put(name, n.doubleValue());
			}
			else {
				problems.add("parameters." + name + ": must be a number between " + min + " and " + max);
				resolved.put(name, fallback);
			}
		}

		void order(String name, List<String> fallback) {
			Object value = given.getOrDefault(name, fallback);
			if (value instanceof List<?> list && list.size() == config.providerIds().size()
					&& list.stream().allMatch(String.class::isInstance)
					&& new HashSet<>(list).equals(new HashSet<>(config.providerIds()))) {
				resolved.put(name, list.stream().map(String.class::cast).toList());
			}
			else {
				problems.add("parameters." + name + ": must list every configured provider once: " + config.providerIds());
				resolved.put(name, fallback);
			}
		}

	}

}

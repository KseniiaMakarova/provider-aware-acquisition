package edu.auk.acquisition.scenario;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import edu.auk.acquisition.feature.FeatureConfiguration;

/**
 * Provider settings as given by a person or a file, before validation. Every field may be missing
 * or out of range; {@link #problems} lists what is wrong.
 */
public final class ScenarioInput {

	public static final BigDecimal MAX_COST = new BigDecimal("1000000");

	public static final long MAX_LATENCY_MS = 3_600_000;

	public static final long MAX_TIMEOUT_MS = 3_600_000;

	private ScenarioInput() {
	}

	/** Settings of one provider; {@code latencyJitterMs} and {@code timeoutMs} are optional. */
	public record Settings(BigDecimal cost, Long latencyMs, Long latencyJitterMs, Long timeoutMs, Double failureRate,
			Boolean available) {
	}

	/**
	 * Everything wrong with the settings, each problem prefixed with its provider; empty if they are
	 * valid. The settings must cover exactly the configured providers.
	 */
	public static List<String> problems(Map<String, Settings> providers, FeatureConfiguration config) {
		List<String> problems = new ArrayList<>();
		if (providers == null) {
			problems.add("providers: settings for " + config.providerIds() + " are required");
			return problems;
		}
		TreeSet<String> missing = new TreeSet<>(config.providerIds());
		missing.removeAll(providers.keySet());
		TreeSet<String> unknown = new TreeSet<>(providers.keySet());
		config.providerIds().forEach(unknown::remove);
		if (!missing.isEmpty() || !unknown.isEmpty()) {
			problems.add("providers: must define exactly the configured providers; missing " + missing + ", unknown "
					+ unknown);
		}
		new TreeMap<>(providers).forEach((id, s) -> {
			if (unknown.contains(id)) {
				return;
			}
			if (s == null) {
				problems.add(id + ": settings are required");
				return;
			}
			if (s.cost() == null || s.cost().signum() < 0 || s.cost().compareTo(MAX_COST) > 0) {
				problems.add(id + ": cost must be zero or positive, at most " + MAX_COST);
			}
			else if (s.cost().stripTrailingZeros().scale() > 4) {
				problems.add(id + ": cost may have at most 4 decimal places");
			}
			if (s.latencyMs() == null || s.latencyMs() < 0 || s.latencyMs() > MAX_LATENCY_MS) {
				problems.add(id + ": latencyMs must be zero or positive, at most " + MAX_LATENCY_MS);
			}
			if (s.latencyJitterMs() != null
					&& (s.latencyJitterMs() < 0 || s.latencyJitterMs() > ProviderScenario.MAX_JITTER_MS)) {
				problems.add(id + ": latencyJitterMs must be between 0 and " + ProviderScenario.MAX_JITTER_MS);
			}
			if (s.timeoutMs() != null && (s.timeoutMs() <= 0 || s.timeoutMs() > MAX_TIMEOUT_MS)) {
				problems.add(id + ": timeoutMs must be positive when given, at most " + MAX_TIMEOUT_MS);
			}
			if (s.failureRate() == null || s.failureRate().isNaN() || s.failureRate() < 0 || s.failureRate() > 1) {
				problems.add(id + ": failureRate must be between 0 and 1");
			}
			if (s.available() == null) {
				problems.add(id + ": available must be true or false");
			}
		});
		return problems;
	}

	/** Converts settings that {@link #problems} found valid. */
	public static Map<String, ProviderSettings> toSettings(Map<String, Settings> providers) {
		Map<String, ProviderSettings> settings = new TreeMap<>();
		providers.forEach((id, s) -> settings.put(id, new ProviderSettings(s.cost(), s.latencyMs(), s.available(),
				s.failureRate(), s.timeoutMs(), s.latencyJitterMs() == null ? 0 : s.latencyJitterMs())));
		return settings;
	}

}

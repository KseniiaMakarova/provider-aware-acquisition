package edu.auk.acquisition.scenario;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import edu.auk.acquisition.feature.FeatureConfiguration;

/**
 * A reproducible set of provider characteristics (cost, latency, jitter, timeout, availability,
 * failure rate) plus the seed for simulated failures and jitter. Changing the scenario never
 * changes the feature grouping or the predictive model (FR-15, ER-8, ER-11).
 *
 * <p>A session keeps a snapshot of its scenario (see {@link #toJson()}), so later changes to the catalog
 * never change how earlier sessions are interpreted. The JSON file format is kept for the archived
 * Phase 3 scenario files.
 */
public record ProviderScenario(String version, String description, long seed, Map<String, ProviderSettings> providers) {

	/** Longest allowed simulated jitter, so expected latencies stay cheap to compute. */
	public static final long MAX_JITTER_MS = 600_000;

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	public ProviderScenario {
		providers = Collections.unmodifiableMap(new TreeMap<>(providers));
	}

	public ProviderSettings settings(String providerId) {
		ProviderSettings settings = providers.get(providerId);
		if (settings == null) {
			throw new IllegalArgumentException("Scenario " + version + " has no settings for provider " + providerId);
		}
		return settings;
	}

	/** The scenario as stored with a session. */
	public String toJson() {
		return MAPPER.writeValueAsString(this);
	}

	public static ProviderScenario fromJson(String json) {
		return MAPPER.readValue(json, ProviderScenario.class);
	}

	/** Loads a scenario file and checks it covers exactly the configured providers with valid values. */
	public static ProviderScenario load(Path path, FeatureConfiguration config) {
		RawScenario raw;
		try {
			raw = MAPPER.readValue(Files.readString(path), RawScenario.class);
		}
		catch (IOException | JacksonException e) {
			throw new ScenarioException("Cannot read scenario " + path.toAbsolutePath(), e);
		}
		if (raw.scenarioVersion() == null || raw.scenarioVersion().isBlank()) {
			throw new ScenarioException("scenarioVersion must not be empty in " + path);
		}
		if (raw.seed() == null || raw.providers() == null) {
			throw new ScenarioException("Scenario " + raw.scenarioVersion() + " needs a seed and provider settings");
		}
		Map<String, ScenarioInput.Settings> input = new TreeMap<>();
		raw.providers()
			.forEach((id, s) -> input.put(id, s == null ? null
					: new ScenarioInput.Settings(s.cost(), s.latencyMs(), s.latencyJitterMs(), s.timeoutMs(),
							s.failureRate(), s.available())));
		List<String> problems = ScenarioInput.problems(input, config);
		if (!problems.isEmpty()) {
			throw new ScenarioException("Scenario " + raw.scenarioVersion() + " is invalid: " + String.join("; ", problems));
		}
		return new ProviderScenario(raw.scenarioVersion(), raw.description(), raw.seed(), ScenarioInput.toSettings(input));
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record RawScenario(String scenarioVersion, String description, Long seed, Map<String, RawSettings> providers) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record RawSettings(BigDecimal cost, Long latencyMs, Boolean available, Double failureRate, Long timeoutMs,
			Long latencyJitterMs) {
	}

}

package edu.auk.acquisition.provider.simulated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import edu.auk.acquisition.SharedFeatureConfig;
import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestcontainersConfiguration;
import edu.auk.acquisition.scenario.CatalogScenario;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ProviderSettings;
import edu.auk.acquisition.scenario.ScenarioCatalog;
import edu.auk.acquisition.scenario.ScenarioKind;

/**
 * The experimental scenario matrix (V10): every preset is default-v1 with exactly the stated change,
 * and in every stochastic preset the simulated outcomes agree with the probabilities and expected
 * times the adaptive policy uses, for every replicate seed.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = TestDataset.FEATURES_DIR_PROPERTY)
class ScenarioMatrixTest {

	static final Path EXPECTED = Path.of("src", "test", "resources", "scenario-matrix-v1.json");

	static final List<String> ORIGINAL = List.of("default-v1", "costly-repayment-v1", "repayment-unavailable-v1",
			"unreliable-v1");

	@Autowired
	ScenarioCatalog catalog;

	static JsonNode expected() throws IOException {
		return JsonMapper.builder().build().readTree(Files.readString(EXPECTED));
	}

	/** default-v1 settings with the given changes of the expected-matrix file. */
	static ProviderSettings settings(JsonNode defaults, JsonNode changes) {
		JsonNode c = changes == null ? JsonMapper.builder().build().createObjectNode() : changes;
		JsonNode timeout = c.has("timeout") ? c.get("timeout") : defaults.get("timeout");
		return new ProviderSettings(new BigDecimal(c.has("cost") ? c.get("cost").asString() : defaults.get("cost").asString()),
				(c.has("latency") ? c : defaults).get("latency").asLong(),
				(c.has("available") ? c : defaults).get("available").asBoolean(),
				(c.has("failure") ? c : defaults).get("failure").asDouble(),
				timeout.isNull() ? null : timeout.asLong(), (c.has("jitter") ? c : defaults).get("jitter").asLong());
	}

	@Test
	void everyPresetIsTheNeutralScenarioWithExactlyTheStatedChange() throws IOException {
		JsonNode expected = expected();
		JsonNode defaults = expected.get("default");
		ProviderScenario neutral = catalog.find("default-v1").orElseThrow();
		for (String id : expected.get("presets").propertyNames()) {
			JsonNode changes = expected.get("presets").get(id).get("changes");
			CatalogScenario stored = catalog.entry(id).orElseThrow();
			assertThat(stored.kind()).as(id).isEqualTo(ScenarioKind.PRESET);
			assertThat(stored.scenario().seed()).as(id).isEqualTo(neutral.seed());
			assertThat(stored.scenario().description()).as(id).contains("not calibrated");
			for (String provider : SharedFeatureConfig.CONFIG.providerIds()) {
				ProviderSettings want = settings(defaults, changes.get(provider));
				assertThat(stored.scenario().settings(provider)).as(id + " " + provider).isEqualTo(want);
				if (!changes.has(provider)) {
					assertThat(stored.scenario().settings(provider)).as(id + " " + provider + " unchanged")
						.isEqualTo(neutral.settings(provider));
				}
			}
		}
	}

	@Test
	void theCatalogHoldsTheOriginalFourAndTheMatrix() throws IOException {
		List<String> presets = catalog.selectable()
			.stream()
			.filter(s -> s.kind() == ScenarioKind.PRESET)
			.map(CatalogScenario::id)
			.toList();
		assertThat(presets).containsAll(ORIGINAL);
		assertThat(presets).containsAll(expected().get("presets").propertyNames());
		assertThat(presets).hasSize(ORIGINAL.size() + expected().get("presets").size());
		assertThat(presets.getFirst()).isEqualTo("default-v1");
	}

	@Test
	void simulatedOutcomesMatchTheProbabilitiesOfEveryStochasticPresetAndReplicate() {
		int n = 20_000;
		int checked = 0;
		for (CatalogScenario entry : catalog.selectable()) {
			ProviderScenario scenario = entry.scenario();
			for (Map.Entry<String, ProviderSettings> p : scenario.providers().entrySet()) {
				ProviderSettings s = p.getValue();
				boolean random = (s.failureRate() > 0 && s.failureRate() < 1) || s.latencyJitterMs() > 0;
				if (!s.available() || !random) {
					continue;
				}
				for (int replicate = 0; replicate <= 5; replicate++) {
					long seed = SimulatedProvider.outcomeSeed(scenario.seed(), replicate);
					int timeouts = 0;
					int successes = 0;
					double charged = 0;
					for (int r = 0; r < n; r++) {
						String record = String.valueOf(r);
						long duration = s.latencyMs() + SimulatedProvider.jitter(seed, record, p.getKey(), s.latencyJitterMs());
						if (s.timeoutMs() != null && duration > s.timeoutMs()) {
							timeouts++;
							charged += s.timeoutMs();
						}
						else {
							charged += duration;
							if (!SimulatedProvider.fails(seed, record, p.getKey(), s.failureRate())) {
								successes++;
							}
						}
					}
					String where = entry.id() + " " + p.getKey() + " replicate " + replicate;
					assertThat((double) timeouts / n).as(where).isCloseTo(s.timeoutProbability(), within(0.015));
					assertThat((double) successes / n).as(where).isCloseTo(s.successProbability(), within(0.015));
					assertThat(charged / n).as(where).isCloseTo(s.expectedChargedLatencyMs(),
							within(0.01 * s.expectedChargedLatencyMs() + 1));
					checked++;
				}
			}
		}
		// unreliable-v1 (3 providers), 3 failure presets, 2 timeout presets; replicates 0 to 5.
		assertThat(checked).isEqualTo((3 + 3 + 2) * 6);
	}

}

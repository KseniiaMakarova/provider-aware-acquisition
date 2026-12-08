package edu.auk.acquisition;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import edu.auk.acquisition.scenario.CatalogScenario;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ProviderSettings;
import edu.auk.acquisition.scenario.ScenarioCatalog;
import edu.auk.acquisition.scenario.ScenarioKind;

/** Provider scenarios for tests. */
public final class TestScenarios {

	/** Folder with the original Phase 3 scenario files, now archived; the catalog presets must match them. */
	public static final Path ARCHIVED_DIR = Path.of("..", "config", "archive", "scenarios-v1");

	public static final Path DEFAULT_FILE = ARCHIVED_DIR.resolve("default.json");

	/**
	 * Spring property that adds the test-only scenarios (test-billing-fails, test-billing-unavailable,
	 * test-timeouts, test-jitter) to the catalog through a test migration.
	 */
	public static final String CATALOG_WITH_TEST_SCENARIOS =
			"spring.flyway.locations=classpath:db/migration,classpath:db/test-scenarios";

	private TestScenarios() {
	}

	/** Every provider: cost 1, latency 200 ms, available, never fails; individual providers can be overridden. */
	public static ProviderScenario neutral(Map<String, ProviderSettings> overrides) {
		return neutral("test-scenario", overrides);
	}

	public static ProviderScenario neutral(String version, Map<String, ProviderSettings> overrides) {
		Map<String, ProviderSettings> settings = new HashMap<>();
		SharedFeatureConfig.CONFIG.providerIds()
			.forEach(id -> settings.put(id, new ProviderSettings(BigDecimal.ONE, 200, true, 0.0)));
		settings.putAll(overrides);
		return new ProviderScenario(version, "test", 42, settings);
	}

	public static ProviderScenario neutral() {
		return neutral(Map.of());
	}

	/** An in-memory catalog holding the given scenarios as presets. */
	public static ScenarioCatalog catalog(String defaultId, ProviderScenario... presets) {
		InMemoryScenarioRepository repository = new InMemoryScenarioRepository();
		for (ProviderScenario preset : presets) {
			repository.insert(new CatalogScenario(preset, preset.version(), ScenarioKind.PRESET, Instant.EPOCH, null));
		}
		return new ScenarioCatalog(repository, defaultId, SharedFeatureConfig.CONFIG, Clock.systemUTC());
	}

}

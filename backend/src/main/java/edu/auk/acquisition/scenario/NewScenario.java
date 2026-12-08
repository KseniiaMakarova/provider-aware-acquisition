package edu.auk.acquisition.scenario;

import java.util.Map;

/**
 * A custom scenario to create. The ID is generated.
 *
 * @param displayName short name, required
 * @param description optional
 * @param seed        seed of the simulated failures and jitter; {@code null} for
 *                    {@link ScenarioCatalog#DEFAULT_SEED}, the seed of every preset, so the same
 *                    record and provider draw the same random numbers as in the presets
 * @param providers   settings of every configured provider
 */
public record NewScenario(String displayName, String description, Long seed,
		Map<String, ScenarioInput.Settings> providers) {
}

package edu.auk.acquisition.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import edu.auk.acquisition.provider.ProviderMetadata;
import edu.auk.acquisition.provider.ProviderRegistry;
import edu.auk.acquisition.scenario.CatalogScenario;
import edu.auk.acquisition.scenario.NewScenario;
import edu.auk.acquisition.scenario.ScenarioCatalog;
import edu.auk.acquisition.scenario.ScenarioExceptions.ScenarioNotFoundException;
import edu.auk.acquisition.scenario.ScenarioInput;
import edu.auk.acquisition.scenario.ScenarioKind;

/**
 * The provider scenario catalog: presets and custom scenarios. Scenarios are never edited; a
 * changed scenario is created as a new one (for example as a copy), and a custom scenario that is
 * no longer needed is deleted, which only removes it from selection.
 */
@RestController
@RequestMapping("/api/v1/scenarios")
class ScenarioController {

	private final ScenarioCatalog scenarios;

	private final ProviderRegistry registry;

	ScenarioController(ScenarioCatalog scenarios, ProviderRegistry registry) {
		this.scenarios = scenarios;
		this.registry = registry;
	}

	/** Selectable scenarios with every provider's characteristics: the default first, then presets, then custom ones. */
	@GetMapping
	ScenariosResponse list() {
		return new ScenariosResponse(scenarios.defaultId(), scenarios.selectable().stream().map(this::view).toList());
	}

	/** One scenario by ID, also when it has been deleted (archived), so stored results can be traced. */
	@GetMapping("/{id}")
	ScenarioView get(@PathVariable String id) {
		return view(scenarios.entry(id).orElseThrow(() -> new ScenarioNotFoundException(id)));
	}

	/** Creates a custom scenario; 400 {@code INVALID_SCENARIO} lists every invalid value. */
	@PostMapping
	ResponseEntity<ScenarioView> create(@RequestBody CreateScenarioRequest request) {
		Map<String, ScenarioInput.Settings> providers = null;
		if (request.providers() != null) {
			providers = new LinkedHashMap<>();
			for (var entry : request.providers().entrySet()) {
				ProviderSettingsRequest p = entry.getValue();
				providers.put(entry.getKey(), p == null ? null
						: new ScenarioInput.Settings(p.cost(), p.latencyMs(), p.latencyJitterMs(), p.timeoutMs(),
								p.failureRate(), p.available()));
			}
		}
		CatalogScenario created = scenarios
			.create(new NewScenario(request.displayName(), request.description(), request.seed(), providers));
		return ResponseEntity.status(HttpStatus.CREATED).body(view(created));
	}

	/**
	 * Deletes a custom scenario by archiving it: it can no longer be selected, but sessions and
	 * results that used it keep their own copy. 409 {@code SCENARIO_PROTECTED} for presets.
	 */
	@DeleteMapping("/{id}")
	ResponseEntity<Void> delete(@PathVariable String id) {
		scenarios.archive(id);
		return ResponseEntity.noContent().build();
	}

	private ScenarioView view(CatalogScenario s) {
		return new ScenarioView(s.id(), s.displayName(), s.scenario().description(), s.kind(), s.scenario().seed(),
				s.id().equals(scenarios.defaultId()), s.createdAt(), s.archivedAt(), registry.metadata(s.scenario()));
	}

	record ScenariosResponse(String defaultScenario, List<ScenarioView> scenarios) {
	}

	/**
	 * @param archivedAt when the scenario was deleted (archived), or {@code null} if it can be selected
	 * @param providers  every provider's settings with the derived success probability, timeout
	 *                   probability and expected charged time
	 */
	record ScenarioView(String id, String displayName, String description, ScenarioKind kind, long seed,
			boolean isDefault, Instant createdAt, Instant archivedAt, List<ProviderMetadata> providers) {
	}

	/** A new custom scenario. Unknown fields are rejected. */
	record CreateScenarioRequest(String displayName, String description, Long seed,
			Map<String, ProviderSettingsRequest> providers) {
	}

	record ProviderSettingsRequest(BigDecimal cost, Long latencyMs, Long latencyJitterMs, Long timeoutMs,
			Double failureRate, Boolean available) {
	}

}

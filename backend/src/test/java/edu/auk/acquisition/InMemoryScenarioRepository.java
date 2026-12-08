package edu.auk.acquisition;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import edu.auk.acquisition.scenario.CatalogScenario;
import edu.auk.acquisition.scenario.ScenarioKind;
import edu.auk.acquisition.scenario.ScenarioRepository;

/** Scenario storage for unit tests, with the same rules as the database: insert once, archive custom ones once. */
public class InMemoryScenarioRepository implements ScenarioRepository {

	private final Map<String, CatalogScenario> scenarios = new LinkedHashMap<>();

	@Override
	public synchronized List<CatalogScenario> findAll() {
		return new ArrayList<>(scenarios.values());
	}

	@Override
	public synchronized Optional<CatalogScenario> find(String id) {
		return Optional.ofNullable(scenarios.get(id));
	}

	@Override
	public synchronized void insert(CatalogScenario scenario) {
		if (scenarios.putIfAbsent(scenario.id(), scenario) != null) {
			throw new IllegalStateException("Scenario " + scenario.id() + " already exists");
		}
	}

	@Override
	public synchronized boolean archive(String id, Instant at) {
		CatalogScenario s = scenarios.get(id);
		if (s == null || s.kind() != ScenarioKind.CUSTOM || s.archivedAt() != null) {
			return false;
		}
		scenarios.put(id, new CatalogScenario(s.scenario(), s.displayName(), s.kind(), s.createdAt(), at));
		return true;
	}

}

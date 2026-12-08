package edu.auk.acquisition.scenario;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Storage of the scenario catalog. Stored scenarios are never changed or deleted. */
public interface ScenarioRepository {

	/** Every stored scenario, archived ones included. */
	List<CatalogScenario> findAll();

	Optional<CatalogScenario> find(String id);

	/** Stores a new scenario with its settings. */
	void insert(CatalogScenario scenario);

	/**
	 * Archives a custom scenario that is not archived yet.
	 *
	 * @return whether a scenario was archived
	 */
	boolean archive(String id, Instant at);

}

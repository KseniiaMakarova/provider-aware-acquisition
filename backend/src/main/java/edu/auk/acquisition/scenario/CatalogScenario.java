package edu.auk.acquisition.scenario;

import java.time.Instant;

/**
 * A scenario as stored in the catalog: the reproducible settings (the same object a session keeps
 * as its snapshot) plus catalog information.
 *
 * @param scenario    ID, description, seed and provider settings; immutable once stored
 * @param displayName short name for people; the ID stays the stable reference
 * @param archivedAt  when a custom scenario was removed from selection, or {@code null}
 */
public record CatalogScenario(ProviderScenario scenario, String displayName, ScenarioKind kind, Instant createdAt,
		Instant archivedAt) {

	public String id() {
		return scenario.version();
	}

	public boolean selectable() {
		return archivedAt == null;
	}

}

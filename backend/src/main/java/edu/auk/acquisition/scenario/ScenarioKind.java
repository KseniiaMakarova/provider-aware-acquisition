package edu.auk.acquisition.scenario;

/** Where a catalog scenario comes from. */
public enum ScenarioKind {

	/** Shipped with the application (database migrations); cannot be archived. */
	PRESET,

	/** Created by a user; can be archived when it is no longer needed. */
	CUSTOM

}

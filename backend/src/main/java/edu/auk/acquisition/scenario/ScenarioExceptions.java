package edu.auk.acquisition.scenario;

import java.util.List;

/** Failures of catalog requests, mapped to HTTP errors by the API. */
public final class ScenarioExceptions {

	private ScenarioExceptions() {
	}

	/** A new scenario has invalid or missing values. */
	public static class InvalidScenarioException extends RuntimeException {

		private final List<String> problems;

		public InvalidScenarioException(List<String> problems) {
			super("The scenario is invalid: " + String.join("; ", problems));
			this.problems = List.copyOf(problems);
		}

		public List<String> problems() {
			return problems;
		}

	}

	public static class ScenarioNotFoundException extends RuntimeException {

		public ScenarioNotFoundException(String id) {
			super("Scenario " + id + " does not exist");
		}

	}

	/** The scenario cannot be archived: it is a preset or the default scenario. */
	public static class ScenarioProtectedException extends RuntimeException {

		public ScenarioProtectedException(String message) {
			super(message);
		}

	}

}

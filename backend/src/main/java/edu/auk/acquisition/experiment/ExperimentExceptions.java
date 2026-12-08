package edu.auk.acquisition.experiment;

import java.util.List;
import java.util.UUID;

/** Failures of experiment requests, mapped to HTTP errors by the API. */
public final class ExperimentExceptions {

	private ExperimentExceptions() {
	}

	public static class InvalidExperimentException extends RuntimeException {

		private final List<String> problems;

		public InvalidExperimentException(List<String> problems) {
			super("The experiment is invalid: " + String.join("; ", problems));
			this.problems = List.copyOf(problems);
		}

		public List<String> problems() {
			return problems;
		}

	}

	public static class ExperimentNotFoundException extends RuntimeException {

		public ExperimentNotFoundException(UUID id) {
			super("Experiment " + id + " does not exist");
		}

	}

	/** The run has not been evaluated yet. */
	public static class EvaluationNotFoundException extends RuntimeException {

		public EvaluationNotFoundException(UUID id) {
			super("Experiment " + id + " has not been evaluated yet");
		}

	}

	/** Only one run can be queued or running at a time. */
	public static class ExperimentInProgressException extends RuntimeException {

		public ExperimentInProgressException() {
			super("Another experiment is queued or running; wait for it to finish or cancel it");
		}

	}

	/** The run is not in a state that allows the request (for example resuming a completed run). */
	public static class ExperimentStateException extends RuntimeException {

		public ExperimentStateException(String message) {
			super(message);
		}

	}

}

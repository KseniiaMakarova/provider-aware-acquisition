package edu.auk.acquisition.experiment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.scenario.ProviderScenario;

/**
 * One batch experiment and everything needed to reproduce it.
 *
 * @param recordIds        the records evaluated, in numeric order
 * @param replicates       replicates of the simulated outcomes for units where they can differ
 * @param policies         complete policy configurations; results refer to them by index
 * @param scenarios        scenario snapshots taken when the run was created; results refer to them by index
 * @param modelVersion     the deployed model that made the predictions (known after the first unit)
 * @param referenceVersion the value reference used by estimates, or {@code null} if no policy used one
 * @param codeVersion      version of the code that ran it
 * @param configHash       SHA-256 of the run's configuration; equal configurations have equal hashes
 * @param totalUnits       units (record, policy, scenario, replicate) in the run
 * @param doneUnits        units with a stored result
 * @param failedUnits      units whose result is an error
 * @param evaluated        whether the offline evaluator has stored an evaluation (or why it could not)
 */
public record ExperimentRun(UUID id, String name, Status status, String datasetSplit, String accessMode,
		RecordSelection recordSelection, List<String> recordIds, int replicates, List<PolicyConfiguration> policies,
		List<ProviderScenario> scenarios, String featureConfigVersion, String modelVersion, String referenceVersion,
		String codeVersion, String configHash, int totalUnits, int doneUnits, int failedUnits, boolean cancelRequested,
		String error, Instant createdAt, Instant startedAt, Instant finishedAt, boolean evaluated) {

	public enum Status {
		QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED;

		public boolean active() {
			return this == QUEUED || this == RUNNING;
		}
	}

	public ExperimentRun {
		recordIds = List.copyOf(recordIds);
		policies = List.copyOf(policies);
		scenarios = List.copyOf(scenarios);
	}

	/** A run without an evaluation. */
	public ExperimentRun(UUID id, String name, Status status, String datasetSplit, String accessMode,
			RecordSelection recordSelection, List<String> recordIds, int replicates, List<PolicyConfiguration> policies,
			List<ProviderScenario> scenarios, String featureConfigVersion, String modelVersion, String referenceVersion,
			String codeVersion, String configHash, int totalUnits, int doneUnits, int failedUnits, boolean cancelRequested,
			String error, Instant createdAt, Instant startedAt, Instant finishedAt) {
		this(id, name, status, datasetSplit, accessMode, recordSelection, recordIds, replicates, policies, scenarios,
				featureConfigVersion, modelVersion, referenceVersion, codeVersion, configHash, totalUnits, doneUnits,
				failedUnits, cancelRequested, error, createdAt, startedAt, finishedAt, false);
	}

}

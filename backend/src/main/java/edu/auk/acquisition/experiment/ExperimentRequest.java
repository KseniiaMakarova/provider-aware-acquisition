package edu.auk.acquisition.experiment;

import java.util.List;
import java.util.Map;

import edu.auk.acquisition.policy.Budget;

/**
 * A run to start.
 *
 * @param records     which records of the served split to evaluate
 * @param policies    policy presets, each optionally with other parameters or a budget
 * @param scenarioIds selectable catalog scenarios; their snapshots are stored with the run
 * @param replicates  replicates for units whose outcomes can differ between replicates (stochastic
 *                    scenarios and the random policy); others run once. Default 1.
 */
public record ExperimentRequest(String name, RecordSelection records, List<PolicyRequest> policies,
		List<String> scenarioIds, Integer replicates) {

	/** @param parameters and budget are optional */
	public record PolicyRequest(String policyId, Map<String, Object> parameters, Budget budget) {
	}

}

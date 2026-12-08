package edu.auk.acquisition.experiment;

import java.util.List;
import java.util.Map;

/**
 * Operational aggregates of a run: costs, simulated times, calls and stop reasons per policy
 * configuration and scenario. They need no labels. Means are over all record and replicate pairs
 * (equal to the mean over replicates, since every replicate has the same records); percentiles are
 * pooled over replicates. Label-based quality metrics are computed offline by the evaluator.
 */
public final class ExperimentSummary {

	private ExperimentSummary() {
	}

	/**
	 * @param units                successful units of this policy and scenario
	 * @param errors               units that failed
	 * @param records              distinct records
	 * @param replicates           replicates per record
	 * @param attemptsMean         provider calls attempted per unit
	 * @param acquisitionsMean     successful provider calls per unit
	 * @param stopReasons          share of units per stop reason
	 * @param providers            per provider: share of units in which it was attempted and acquired
	 * @param executionUsMean      real processing time per unit, in microseconds
	 */
	public record Group(int policyIndex, int scenarioIndex, int units, int errors, int records, int replicates,
			Stats cost, Stats simulatedMs, double attemptsMean, double acquisitionsMean, double failuresMean,
			double timeoutsMean, Map<String, Double> stopReasons, Map<String, ProviderUse> providers,
			double executionUsMean) {
	}

	public record Stats(double mean, double median, double p95, double min, double max) {
	}

	/** @param attempted share of units that called the provider; acquired: share that got its features */
	public record ProviderUse(double attempted, double acquired) {
	}

	/** Groups of a run, in policy then scenario order. */
	public record RunSummary(List<Group> groups) {
	}

}

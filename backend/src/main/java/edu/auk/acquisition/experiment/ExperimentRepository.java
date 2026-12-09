package edu.auk.acquisition.experiment;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Storage of experiment runs and their unit results. */
public interface ExperimentRepository {

	/**
	 * Stores a new run.
	 *
	 * @throws ExperimentExceptions.ExperimentInProgressException if another run is queued or running
	 */
	void insert(ExperimentRun run);

	Optional<ExperimentRun> find(UUID id);

	/** Runs, newest first. */
	List<ExperimentRun> list(int limit);

	/** Marks a run as running (sets the start time once). */
	void markRunning(UUID id, Instant at);

	/**
	 * Puts a failed or cancelled run back in the queue.
	 *
	 * @return whether the run was requeued
	 * @throws ExperimentExceptions.ExperimentInProgressException if another run is queued or running
	 */
	boolean requeue(UUID id);

	/** Sets the final status, error and end time. */
	void finish(UUID id, ExperimentRun.Status status, String error, Instant at);

	void requestCancel(UUID id);

	boolean cancelRequested(UUID id);

	void setVersions(UUID id, String modelVersion, String referenceVersion);

	/** Units of the run that already have a result. */
	Set<UnitResult.UnitKey> storedUnits(UUID runId);

	/** Stores results; results of units already stored are ignored. Updates the progress counters. */
	void addResults(UUID runId, List<UnitResult> results);

	/** Marks every queued or running run as failed (after a restart interrupted it). */
	int failInterrupted(String error, Instant at);

	/** One page of results, optionally of one policy, scenario or record. */
	List<UnitResult> results(UUID runId, ResultFilter filter, int offset, int limit);

	int countResults(UUID runId, ResultFilter filter);

	/** Every result of the run, in key order, without loading them all at once. */
	void forEachResult(UUID runId, Consumer<UnitResult> consumer);

	/** Operational aggregates per policy and scenario, computed from successful units. */
	List<ExperimentSummary.Group> summary(UUID runId);

	/** Stores the evaluation of a run, replacing an earlier one. */
	void storeEvaluation(UUID runId, StoredEvaluation evaluation);

	Optional<StoredEvaluation> evaluation(UUID runId);

	/** The evaluation state (status and note, without the payload) of each given run that has one. */
	Map<UUID, EvaluationState> evaluationStates(Collection<UUID> runIds);

	/**
	 * @param status {@code OK}, or {@code ERROR} if the run could not or should not be evaluated
	 * @param note   the evaluator's reason for {@code ERROR}, e.g. that a run is not evaluated by design
	 */
	record EvaluationState(String status, String note) {
	}

	/**
	 * An evaluation computed offline from held-out labels: aggregates only.
	 *
	 * @param payloadJson the evaluator's output, or {@code null} if the run could not be evaluated
	 * @param error       why the run could not be evaluated, or {@code null}
	 */
	record StoredEvaluation(String status, String evaluatorVersion, String labelsSha256, String payloadJson,
			String error, Instant evaluatedAt) {
	}

	/** @param policyIndex, scenarioIndex, recordId optional filters ({@code null} = all) */
	record ResultFilter(Integer policyIndex, Integer scenarioIndex, String recordId) {

		public static final ResultFilter ALL = new ResultFilter(null, null, null);

	}

}

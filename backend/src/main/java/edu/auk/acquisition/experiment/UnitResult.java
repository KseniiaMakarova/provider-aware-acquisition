package edu.auk.acquisition.experiment;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * The result of one unit of a run: one record under one policy configuration, one scenario and
 * one replicate. It holds probabilities, costs, times and the providers called, never feature
 * values or labels.
 *
 * @param attempts     provider calls attempted
 * @param acquisitions provider calls that returned their features
 * @param steps        every provider call in order
 * @param firstDecisionEig expected information gain (bits) of every provider the policy estimated at its first
 *                     decision (the first call, or the stop if it stopped at once);
 *                     {@code null} for policies without estimates
 * @param executionUs  real processing time of the unit in microseconds (not simulated time)
 * @param error        why the unit failed, for {@code ERROR} results
 */
public record UnitResult(int policyIndex, int scenarioIndex, String recordId, int replicate, Status status,
		Double initialProbability, Double finalProbability, BigDecimal totalCost, Long simulatedMs, Integer attempts,
		Integer acquisitions, Integer failures, Integer timeouts, String stopReason, List<StepTrace> steps,
		Map<String, Double> firstDecisionEig, Long executionUs, String error) {

	public enum Status {
		OK, ERROR
	}

	/**
	 * One provider call of a unit.
	 *
	 * @param outcome          {@code SUCCESS}, {@code FAILURE} or {@code TIMEOUT}
	 * @param probabilityAfter the prediction after a successful call, otherwise {@code null}
	 * @param eigBits          the call's expected information gain at the decision, for policies that estimate it
	 * @param score            the call's score at the decision, for the adaptive policy
	 */
	public record StepTrace(String providerId, String outcome, Double probabilityAfter, BigDecimal chargedCost,
			long simulatedMs, Double eigBits, Double score) {
	}

	public UnitKey key() {
		return new UnitKey(policyIndex, scenarioIndex, recordId, replicate);
	}

	static UnitResult error(UnitKey key, String message) {
		return new UnitResult(key.policyIndex(), key.scenarioIndex(), key.recordId(), key.replicate(), Status.ERROR,
				null, null, null, null, null, null, null, null, null, null, null, null, message);
	}

	/** Identifies a unit within a run. */
	public record UnitKey(int policyIndex, int scenarioIndex, String recordId, int replicate) {
	}

}

package edu.auk.acquisition.session;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import edu.auk.acquisition.policy.DecisionDetails;

/**
 * One recorded provider call attempt (FR-12), with the details of the decision that chose it.
 *
 * @param failureType     FAILURE or TIMEOUT for a failed call; {@code null} on success
 * @param decisionDetails the policy's view of every provider at the decision; {@code null} for
 *                        steps recorded before decision details were stored
 * @param providerExecutionMicros real time spent inside the provider call, in microseconds, separate
 *                        from the simulated latency; {@code null} for steps recorded before it was stored
 */
public record AcquisitionStep(int stepNumber, String providerId, String decisionReason, String status,
		String failureType, String failureReason, Map<String, Double> returnedFeatures, BigDecimal configuredCost,
		BigDecimal chargedCost, long simulatedLatencyMs, long executionMs, Integer predictionSequenceNumber,
		DecisionDetails decisionDetails, Instant createdAt, Long providerExecutionMicros) {

	/** A step without a recorded provider execution time. */
	public AcquisitionStep(int stepNumber, String providerId, String decisionReason, String status,
			String failureType, String failureReason, Map<String, Double> returnedFeatures, BigDecimal configuredCost,
			BigDecimal chargedCost, long simulatedLatencyMs, long executionMs, Integer predictionSequenceNumber,
			DecisionDetails decisionDetails, Instant createdAt) {
		this(stepNumber, providerId, decisionReason, status, failureType, failureReason, returnedFeatures,
				configuredCost, chargedCost, simulatedLatencyMs, executionMs, predictionSequenceNumber, decisionDetails,
				createdAt, null);
	}

}

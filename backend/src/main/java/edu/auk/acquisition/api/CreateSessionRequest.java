package edu.auk.acquisition.api;

import java.math.BigDecimal;
import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import edu.auk.acquisition.policy.Budget;

/**
 * Body of {@code POST /api/v1/sessions}. Unknown fields are rejected.
 *
 * @param policyId         a policy preset (see {@code GET /api/v1/policies})
 * @param scenarioId       provider scenario ID; optional, the default scenario if omitted
 * @param policyParameters optional: parameters of the preset's policy family to change
 * @param budget           optional: limits that replace the preset's budget
 */
public record CreateSessionRequest(@NotBlank @Size(max = 64) String recordId, @NotBlank @Size(max = 64) String policyId,
		@Size(min = 1, max = 64) String scenarioId, Map<String, Object> policyParameters, BudgetRequest budget) {

	/** Every limit is optional. */
	public record BudgetRequest(Integer maxAttempts, BigDecimal maxCost, Long maxSimulatedMs) {

		Budget toBudget() {
			return new Budget(maxAttempts, maxCost, maxSimulatedMs);
		}

	}

}

package edu.auk.acquisition.policy;

/** Why a session stopped acquiring (FR-8). */
public enum StopReason {

	/** Every configured provider was acquired successfully. */
	ALL_PROVIDERS_ACQUIRED,

	/** No provider is left that is available and not yet attempted (some failed or are unavailable). */
	NO_FEASIBLE_PROVIDERS,

	/** Providers are left, but none fits the session's budget (attempts, cost or simulated time). */
	BUDGET_EXHAUSTED,

	/** The policy judged that no further acquisition is worthwhile: no feasible provider has a positive net expected value (adaptive policy). */
	INSUFFICIENT_EXPECTED_BENEFIT,

	/** The current prediction is certain enough for the policy's threshold (simple threshold policy). */
	CONFIDENT_ENOUGH,

	/** The policy never acquires anything (the initial-information reference). */
	INITIAL_INFORMATION_ONLY

}

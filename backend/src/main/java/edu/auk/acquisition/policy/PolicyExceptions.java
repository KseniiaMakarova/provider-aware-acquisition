package edu.auk.acquisition.policy;

import java.util.Collection;
import java.util.List;

/** Failures of policy requests, mapped to HTTP errors by the API. */
public final class PolicyExceptions {

	private PolicyExceptions() {
	}

	/** No preset or policy family with this ID. */
	public static class UnknownPolicyException extends RuntimeException {

		public UnknownPolicyException(String policyId, Collection<String> available) {
			super("Policy " + policyId + " is not supported; available: " + available);
		}

	}

	/** Invalid parameters or budget. */
	public static class InvalidPolicyException extends RuntimeException {

		private final List<String> problems;

		public InvalidPolicyException(List<String> problems) {
			super("The policy configuration is invalid: " + String.join("; ", problems));
			this.problems = List.copyOf(problems);
		}

		public List<String> problems() {
			return problems;
		}

	}

}

package edu.auk.acquisition.api;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import edu.auk.acquisition.policy.Budget;
import edu.auk.acquisition.policy.PolicyCatalog;
import edu.auk.acquisition.policy.PolicyCatalog.PolicyPreset;
import edu.auk.acquisition.policy.PolicyConfiguration;

@RestController
@RequestMapping("/api/v1/policies")
class PolicyController {

	private final PolicyCatalog policies;

	PolicyController(PolicyCatalog policies) {
		this.policies = policies;
	}

	/** Policy presets a session can use, with their family, version, parameters and budget. */
	@GetMapping
	PoliciesResponse list() {
		return new PoliciesResponse(policies.presets().stream().map(this::view).toList(), PolicyCatalog.FAMILIES);
	}

	private PolicyView view(PolicyPreset preset) {
		PolicyConfiguration c = preset.configuration();
		return new PolicyView(preset.id(), c.family(), c.version(), preset.description(),
				policies.policy(c).valueSampleSize().isPresent(), c.parameters(),
				c.budget().unlimited() ? null : c.budget(), c.key());
	}

	/** @param families the policy families; a session uses a preset, optionally with other parameters or a budget */
	record PoliciesResponse(List<PolicyView> policies, List<String> families) {
	}

	/**
	 * @param id     preset ID, used as {@code policyId} when starting a session
	 * @param budget the preset's limits, or {@code null} for none
	 * @param key    stable key of the decision behavior
	 */
	record PolicyView(String id, String family, String version, String description, boolean usesValueEstimates,
			Map<String, Object> parameters, Budget budget, String key) {
	}

}

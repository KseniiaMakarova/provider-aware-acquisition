package edu.auk.acquisition;

import java.nio.file.Path;

import edu.auk.acquisition.policy.AdaptivePolicySettings;
import edu.auk.acquisition.policy.PolicyCatalog;
import edu.auk.acquisition.policy.StaticImportanceSettings;

/** The policy catalog with the real configuration files, for tests without Spring. */
public final class TestPolicies {

	public static final Path ADAPTIVE_FILE = Path.of("..", "config", "policies", "adaptive-v1.json");

	public static final Path STATIC_IMPORTANCE_FILE = Path.of("..", "config", "policies", "static-importance-v1.json");

	private TestPolicies() {
	}

	public static AdaptivePolicySettings adaptive() {
		return AdaptivePolicySettings.load(ADAPTIVE_FILE);
	}

	public static StaticImportanceSettings importance() {
		return StaticImportanceSettings.load(STATIC_IMPORTANCE_FILE, SharedFeatureConfig.CONFIG);
	}

	public static PolicyCatalog catalog() {
		return new PolicyCatalog(SharedFeatureConfig.CONFIG, adaptive(), importance());
	}

}

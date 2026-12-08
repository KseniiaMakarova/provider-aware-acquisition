package edu.auk.acquisition.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import edu.auk.acquisition.TestPolicies;
import edu.auk.acquisition.TestScenarios;
import edu.auk.acquisition.policy.PolicyCatalog;
import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ProviderSettings;

/** How a run is planned: record selection, replicates per unit, unit counts and the configuration hash. */
class ExperimentPlanningTest {

	static final List<String> SERVED = List.of("4", "12", "18", "27", "150", "1001");

	final PolicyCatalog catalog = TestPolicies.catalog();

	static List<String> resolve(RecordSelection selection, List<String> problems) {
		return selection.resolve(SERVED, problems);
	}

	@Test
	void recordSelectionsAreReproducibleAndValidated() {
		List<String> problems = new ArrayList<>();
		assertThat(resolve(new RecordSelection(RecordSelection.Mode.ALL, null, null, null), problems))
			.isEqualTo(SERVED);
		List<String> sample = resolve(new RecordSelection(RecordSelection.Mode.SAMPLE, 3, 7L, null), problems);
		assertThat(sample).hasSize(3).isSubsetOf(SERVED).isEqualTo(resolve(
				new RecordSelection(RecordSelection.Mode.SAMPLE, 3, 7L, null), problems));
		assertThat(sample).isSortedAccordingTo((a, b) -> Integer.compare(SERVED.indexOf(a), SERVED.indexOf(b)));
		assertThat(resolve(new RecordSelection(RecordSelection.Mode.LIST, null, null, List.of("150", "4")), problems))
			.containsExactly("4", "150");
		assertThat(problems).isEmpty();

		resolve(new RecordSelection(RecordSelection.Mode.SAMPLE, 99, null, null), problems);
		resolve(new RecordSelection(RecordSelection.Mode.LIST, null, null, List.of("4", "4", "999")), problems);
		resolve(new RecordSelection(null, null, null, null), problems);
		assertThat(problems).anySatisfy(p -> assertThat(p).contains("sampleSize"))
			.anySatisfy(p -> assertThat(p).contains("duplicates"))
			.anySatisfy(p -> assertThat(p).contains("[999]"))
			.anySatisfy(p -> assertThat(p).contains("mode"));
	}

	@Test
	void onlyUnitsWhoseOutcomesCanDifferGetReplicates() {
		ProviderScenario neutral = TestScenarios.neutral();
		ProviderScenario failing = TestScenarios.neutral(
				Map.of("BILLING_HISTORY", new ProviderSettings(BigDecimal.ONE, 200, true, 0.3)));
		ProviderScenario alwaysFails = TestScenarios.neutral(
				Map.of("BILLING_HISTORY", new ProviderSettings(BigDecimal.ONE, 200, true, 1.0)));
		ProviderScenario jitter = TestScenarios.neutral(
				Map.of("BILLING_HISTORY", new ProviderSettings(BigDecimal.ONE, 200, true, 0, null, 100)));
		ProviderScenario unavailableJitter = TestScenarios.neutral(
				Map.of("BILLING_HISTORY", new ProviderSettings(BigDecimal.ONE, 200, false, 0.5, null, 100)));
		assertThat(ExperimentService.stochastic(neutral)).isFalse();
		assertThat(ExperimentService.stochastic(failing)).isTrue();
		assertThat(ExperimentService.stochastic(alwaysFails)).isFalse();
		assertThat(ExperimentService.stochastic(jitter)).isTrue();
		assertThat(ExperimentService.stochastic(unavailableJitter)).isFalse();

		PolicyConfiguration full = catalog.configure("FULL_ACQUISITION", null, null);
		PolicyConfiguration random = catalog.configure("RANDOM", null, null);
		assertThat(ExperimentService.replicatesFor(full, neutral, 5)).isEqualTo(1);
		assertThat(ExperimentService.replicatesFor(full, failing, 5)).isEqualTo(5);
		assertThat(ExperimentService.replicatesFor(random, neutral, 5)).isEqualTo(5);
		assertThat(ExperimentService.totalUnits(10, List.of(full, random), List.of(neutral, failing), 5))
			.isEqualTo(10 * (1 + 5 + 5 + 5));
	}

	@Test
	void pendingUnitsSkipStoredOnesAndFollowAFixedOrder() {
		PolicyConfiguration full = catalog.configure("FULL_ACQUISITION", null, null);
		ProviderScenario failing = TestScenarios.neutral(
				Map.of("BILLING_HISTORY", new ProviderSettings(BigDecimal.ONE, 200, true, 0.3)));
		ExperimentRun run = new ExperimentRun(null, "t", ExperimentRun.Status.QUEUED, "validation", "DEVELOPMENT",
				null, List.of("4", "12"), 2, List.of(full), List.of(TestScenarios.neutral(), failing), "fg-2", null, null,
				"x", "h", 6, 0, 0, false, null, null, null, null);
		List<UnitResult.UnitKey> all = ExperimentRunner.pending(run, Set.of());
		assertThat(all).containsExactly(new UnitResult.UnitKey(0, 0, "4", 1), new UnitResult.UnitKey(0, 0, "12", 1),
				new UnitResult.UnitKey(0, 1, "4", 1), new UnitResult.UnitKey(0, 1, "12", 1),
				new UnitResult.UnitKey(0, 1, "4", 2), new UnitResult.UnitKey(0, 1, "12", 2));
		assertThat(ExperimentRunner.pending(run, Set.of(all.get(0), all.get(4)))).hasSize(4)
			.doesNotContain(all.get(0), all.get(4));
	}

	@Test
	void equalConfigurationsHaveEqualHashes() {
		List<PolicyConfiguration> policies = List.of(catalog.configure("ADAPTIVE", null, null));
		List<ProviderScenario> scenarios = List.of(TestScenarios.neutral());
		String hash = ExperimentService.configHash("validation", List.of("4", "12"), policies, scenarios, 1);
		assertThat(hash).hasSize(64)
			.isEqualTo(ExperimentService.configHash("validation", List.of("4", "12"), policies, scenarios, 1));
		assertThat(ExperimentService.configHash("validation", List.of("4", "12"), policies, scenarios, 2))
			.isNotEqualTo(hash);
		assertThat(ExperimentService.configHash("test", List.of("4", "12"), policies, scenarios, 1)).isNotEqualTo(hash);
		assertThat(ExperimentService.configHash("validation", List.of("4", "12"),
				List.of(catalog.configure("ADAPTIVE", Map.of("sampleSize", 50), null)), scenarios, 1))
			.isNotEqualTo(hash);
	}

}

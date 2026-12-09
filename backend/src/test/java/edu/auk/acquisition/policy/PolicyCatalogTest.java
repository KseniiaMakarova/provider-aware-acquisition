package edu.auk.acquisition.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import edu.auk.acquisition.TestPolicies;
import edu.auk.acquisition.policy.PolicyExceptions.InvalidPolicyException;
import edu.auk.acquisition.policy.PolicyExceptions.UnknownPolicyException;

class PolicyCatalogTest {

	final PolicyCatalog catalog = TestPolicies.catalog();

	@Test
	void presetsCoverEveryFamilyAndKeepTheExistingIds() {
		assertThat(catalog.presets()).extracting(PolicyCatalog.PolicyPreset::id)
			.containsExactly("ADAPTIVE", "FIXED_ORDER", "FULL_ACQUISITION", "STATIC_IMPORTANCE", "REPAYMENT_FIRST",
					"COST_FIRST", "LATENCY_FIRST", "RANDOM", "SIMPLE_THRESHOLD", "INITIAL_ONLY");
		assertThat(catalog.presets()).extracting(p -> p.configuration().family())
			.containsAll(PolicyCatalog.FAMILIES);
		assertThat(catalog.presets()).allSatisfy(p -> {
			assertThat(p.description()).isNotBlank();
			assertThat(catalog.policy(p.configuration()).id()).isEqualTo(p.configuration().family());
			assertThat(catalog.policy(p.configuration()).version()).isEqualTo(p.configuration().version());
		});
	}

	@Test
	void theExistingPoliciesKeepTheirVersionsAndParameters() {
		PolicyConfiguration adaptive = catalog.preset("ADAPTIVE").orElseThrow().configuration();
		assertThat(adaptive.version()).isEqualTo("adaptive-v1");
		assertThat(adaptive.parameters()).containsEntry("sampleSize", 200)
			.containsEntry("costWeightBitsPerUnit", 0.005)
			.containsEntry("latencyWeightBitsPerSecond", 0.005);
		assertThat(adaptive.budget().unlimited()).isTrue();
		assertThat(catalog.preset("FIXED_ORDER").orElseThrow().configuration().version()).isEqualTo("fixed-order-v1");
		assertThat(catalog.preset("FIXED_ORDER").orElseThrow().configuration().parameters()).containsEntry("order",
				List.of("REPAYMENT_HISTORY", "BILLING_HISTORY", "PAYMENT_HISTORY"));
		assertThat(catalog.preset("FULL_ACQUISITION").orElseThrow().configuration().version())
			.isEqualTo("full-acquisition-v1");
	}

	@Test
	void repaymentFirstIsStaticImportanceWithOneCall() {
		PolicyConfiguration repaymentFirst = catalog.preset("REPAYMENT_FIRST").orElseThrow().configuration();
		assertThat(repaymentFirst.family()).isEqualTo("STATIC_IMPORTANCE");
		assertThat(repaymentFirst.budget()).isEqualTo(new Budget(1, null, null));
		PolicyConfiguration same = catalog.configure("STATIC_IMPORTANCE", null, new Budget(1, null, null));
		assertThat(same.key()).isEqualTo(repaymentFirst.key());
		assertThat(repaymentFirst.key())
			.isEqualTo("STATIC_IMPORTANCE@static-importance-v1[order=(REPAYMENT_HISTORY|PAYMENT_HISTORY|BILLING_HISTORY),"
					+ "maxAttempts=1]");
	}

	@Test
	void parametersAndBudgetsCanBeChangedPerSession() {
		PolicyConfiguration c = catalog.configure("ADAPTIVE", Map.of("costWeightBitsPerUnit", 0.04, "sampleSize", 50),
				new Budget(2, new BigDecimal("3"), 5000L));
		assertThat(c.presetId()).isEqualTo("ADAPTIVE");
		assertThat(c.parameters()).containsEntry("costWeightBitsPerUnit", 0.04)
			.containsEntry("sampleSize", 50)
			.containsEntry("latencyWeightBitsPerSecond", 0.005);
		assertThat(c.key()).isEqualTo("ADAPTIVE@adaptive-v1[costWeightBitsPerUnit=0.04,latencyWeightBitsPerSecond=0.005,"
				+ "sampleSize=50,maxAttempts=2,maxCost=3,maxSimulatedMs=5000]");
		assertThat(catalog.policy(c).valueSampleSize()).hasValue(50);
		// The preset's own budget is kept unless another one is given.
		assertThat(catalog.configure("REPAYMENT_FIRST", null, null).budget().maxAttempts()).isEqualTo(1);
		assertThat(catalog.configure("REPAYMENT_FIRST", null, new Budget(2, null, null)).budget().maxAttempts())
			.isEqualTo(2);
		assertThat(catalog.configure("STATIC_IMPORTANCE",
				Map.of("order", List.of("PAYMENT_HISTORY", "REPAYMENT_HISTORY", "BILLING_HISTORY")), null)
			.parameters()
			.get("order")).isEqualTo(List.of("PAYMENT_HISTORY", "REPAYMENT_HISTORY", "BILLING_HISTORY"));
	}

	@Test
	void invalidConfigurationsListEveryProblem() {
		assertThatThrownBy(() -> catalog.configure("ADAPTIVE",
				Map.of("sampleSize", 0, "costWeightBitsPerUnit", -1, "oracle", true), new Budget(-1, null, null)))
			.isInstanceOfSatisfying(InvalidPolicyException.class, e -> assertThat(e.problems()).containsExactly(
					"parameters.sampleSize: must be a whole number between 1 and 1000",
					"parameters.costWeightBitsPerUnit: must be a number between 0.0 and 100.0",
					"parameters.oracle: not a parameter of ADAPTIVE", "budget.maxAttempts: must be between 0 and 1000"));
		assertThatThrownBy(() -> catalog.configure("RANDOM", Map.of("seed", 1.5), null))
			.isInstanceOf(InvalidPolicyException.class)
			.hasMessageContaining("seed");
		assertThatThrownBy(() -> catalog.configure("FIXED_ORDER", Map.of("order", List.of("REPAYMENT_HISTORY")), null))
			.isInstanceOf(InvalidPolicyException.class)
			.hasMessageContaining("every configured provider");
		assertThatThrownBy(() -> catalog.configure("COST_FIRST", Map.of("seed", 3), null))
			.isInstanceOf(InvalidPolicyException.class)
			.hasMessageContaining("not a parameter of COST_FIRST");
		assertThatThrownBy(() -> catalog.configure("ORACLE", null, null)).isInstanceOf(UnknownPolicyException.class)
			.hasMessageContaining("REPAYMENT_FIRST");
		assertThatThrownBy(() -> catalog.configureFamily("ORACLE", Map.of(), null))
			.isInstanceOf(UnknownPolicyException.class);
	}

	@Test
	void storedConfigurationsRoundTripThroughJsonAndKeepTheirKey() {
		JsonMapper json = JsonMapper.builder().build();
		for (PolicyCatalog.PolicyPreset preset : catalog.presets()) {
			PolicyConfiguration c = catalog.configure(preset.id(), null, new Budget(2, new BigDecimal("2.5"), 900L));
			PolicyConfiguration read = json.readValue(json.writeValueAsString(c), PolicyConfiguration.class);
			assertThat(read.key()).isEqualTo(c.key());
			assertThat(catalog.policy(read).parameters()).isEqualTo(catalog.policy(c).parameters());
			assertThat(read.budget()).isEqualTo(c.budget());
		}
	}

	@Test
	void sessionsStoredWithoutAConfigurationUseThePresetOfTheirPolicyId() {
		assertThat(catalog.forSession("ADAPTIVE", null).key())
			.isEqualTo(catalog.preset("ADAPTIVE").orElseThrow().configuration().key());
		PolicyConfiguration stored = catalog.configure("ADAPTIVE", Map.of("sampleSize", 25), null);
		assertThat(catalog.forSession("ADAPTIVE", stored)).isSameAs(stored);
	}

}

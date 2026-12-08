package edu.auk.acquisition.policy;

import static edu.auk.acquisition.policy.PolicyContexts.context;
import static edu.auk.acquisition.policy.PolicyContexts.initial;
import static edu.auk.acquisition.policy.PolicyContexts.neutralProviders;
import static edu.auk.acquisition.policy.PolicyContexts.provider;
import static edu.auk.acquisition.policy.PolicyContexts.providers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

import edu.auk.acquisition.TestPolicies;
import edu.auk.acquisition.provider.ProviderMetadata;
import edu.auk.acquisition.scenario.ProviderSettings;

/** The simple comparison strategies: their orders, ties, stop rules and independence from the record. */
class BaselinePoliciesTest {

	static final String REPAYMENT = "REPAYMENT_HISTORY";
	static final String BILLING = "BILLING_HISTORY";
	static final String PAYMENT = "PAYMENT_HISTORY";

	static String acquired(AcquisitionDecision decision) {
		return ((AcquisitionDecision.Acquire) decision).providerId();
	}

	/** Runs a policy in a context where every call succeeds and returns the providers in the order acquired. */
	static List<String> path(AcquisitionPolicy policy, List<ProviderMetadata> providers) {
		List<String> acquired = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			AcquisitionDecision decision = policy.selectNext(context(acquired, acquired, providers, null));
			if (decision instanceof AcquisitionDecision.Stop) {
				return acquired;
			}
			acquired.add(acquired(decision));
		}
		throw new AssertionError("policy did not stop");
	}

	@Test
	void staticImportanceFollowsItsOrderAndSkipsInfeasibleProviders() {
		StaticImportancePolicy policy = new StaticImportancePolicy(TestPolicies.importance());
		assertThat(path(policy, neutralProviders())).containsExactly(REPAYMENT, PAYMENT, BILLING);
		assertThat(path(policy, providers(provider(REPAYMENT, 1, 200, false, 0)))).containsExactly(PAYMENT, BILLING);
		AcquisitionDecision afterFailure = policy.selectNext(context(List.of(), List.of(REPAYMENT), neutralProviders(), null));
		assertThat(acquired(afterFailure)).isEqualTo(PAYMENT);
		assertThat(policy.version()).isEqualTo("static-importance-v1");
		assertThat(policy.parameters()).containsEntry("order", List.of(REPAYMENT, PAYMENT, BILLING));
	}

	@Test
	void costFirstPrefersTheCheapestThenTheFastestThenConfigurationOrder() {
		CostFirstPolicy policy = new CostFirstPolicy();
		assertThat(path(policy, providers(provider(REPAYMENT, 10, 200, true, 0)))).containsExactly(BILLING, PAYMENT,
				REPAYMENT);
		assertThat(path(policy, neutralProviders())).containsExactly(REPAYMENT, BILLING, PAYMENT);
		assertThat(path(policy, providers(provider(BILLING, 1, 900, true, 0)))).containsExactly(REPAYMENT, PAYMENT,
				BILLING);
	}

	@Test
	void latencyFirstUsesTheExpectedChargedTimeThenCostThenConfigurationOrder() {
		LatencyFirstPolicy policy = new LatencyFirstPolicy();
		// Repayment: 600-1400 ms with a 1000 ms timeout (expected about 900 ms); Payment 300-700 ms (500 ms).
		List<ProviderMetadata> unreliable = providers(
				provider(REPAYMENT, new ProviderSettings(BigDecimal.ONE, 600, true, 0.1, 1000L, 800)),
				provider(PAYMENT, new ProviderSettings(BigDecimal.ONE, 300, true, 0, 600L, 400)));
		assertThat(path(policy, unreliable)).containsExactly(BILLING, PAYMENT, REPAYMENT);
		assertThat(path(policy, providers(provider(REPAYMENT, 5, 200, true, 0)))).containsExactly(BILLING, PAYMENT,
				REPAYMENT);
		assertThat(path(policy, neutralProviders())).containsExactly(REPAYMENT, BILLING, PAYMENT);
	}

	@Test
	void randomOrderIsReproducibleAndDependsOnlyOnTheSeeds() {
		RandomPolicy policy = new RandomPolicy(1);
		Map<List<String>, Integer> counts = new HashMap<>();
		for (long seed = 0; seed < 6000; seed++) {
			AcquisitionContext context = withSeed(initial(neutralProviders(), null), seed);
			List<String> order = policy.order(context);
			assertThat(order).isEqualTo(policy.order(withSeed(initial(neutralProviders(), null), seed)));
			assertThat(new HashSet<>(order)).isEqualTo(Set.of(REPAYMENT, BILLING, PAYMENT));
			// The order does not depend on the observed values or the prediction.
			assertThat(policy.order(withSeed(context(List.of(REPAYMENT), List.of(REPAYMENT), neutralProviders(), null),
					seed))).isEqualTo(order);
			counts.merge(order, 1, Integer::sum);
		}
		assertThat(counts).hasSize(6);
		counts.values().forEach(n -> assertThat(n / 6000.0).isCloseTo(1 / 6.0, within(0.03)));
		long differing = LongStream.range(0, 500)
			.filter(s -> !new RandomPolicy(1).order(withSeed(initial(neutralProviders(), null), s))
				.equals(new RandomPolicy(2).order(withSeed(initial(neutralProviders(), null), s))))
			.count();
		assertThat(differing).isGreaterThan(300);
	}

	@Test
	void randomPolicyFollowsItsOrderOverTheFeasibleProviders() {
		RandomPolicy policy = new RandomPolicy(1);
		AcquisitionContext context = withSeed(initial(neutralProviders(), null), 42);
		List<String> order = policy.order(context);
		assertThat(acquired(policy.selectNext(context))).isEqualTo(order.getFirst());
		AcquisitionContext later = withSeed(context(List.of(order.getFirst()), List.of(order.getFirst()),
				neutralProviders(), null), 42);
		assertThat(acquired(policy.selectNext(later))).isEqualTo(order.get(1));
	}

	@Test
	void initialOnlyNeverAcquires() {
		AcquisitionDecision decision = new InitialOnlyPolicy().selectNext(initial(neutralProviders(), null));
		assertThat(decision).isInstanceOf(AcquisitionDecision.Stop.class);
		assertThat(((AcquisitionDecision.Stop) decision).stopReason()).isEqualTo(StopReason.INITIAL_INFORMATION_ONLY);
		assertThat(decision.details().candidates()).allSatisfy(c -> assertThat(c.selected()).isFalse());
	}

	@Test
	void simpleThresholdContinuesWhileUncertainAndStopsWhenCertainEnough() {
		SimpleThresholdPolicy policy = new SimpleThresholdPolicy(0.7, TestPolicies.importance());
		// H(0.3) = 0.881 bits > 0.7: continue with Repayment History.
		assertThat(acquired(policy.selectNext(withProbability(initial(neutralProviders(), null), 0.3))))
			.isEqualTo(REPAYMENT);
		// H(0.1) = 0.469 bits <= 0.7: stop.
		AcquisitionDecision stop = policy.selectNext(withProbability(initial(neutralProviders(), null), 0.1));
		assertThat(((AcquisitionDecision.Stop) stop).stopReason()).isEqualTo(StopReason.CONFIDENT_ENOUGH);
		assertThat(stop.reason()).contains("0.1000");
		// Without feasible providers the usual feasibility stop applies, whatever the probability.
		AcquisitionContext done = context(List.of(REPAYMENT, BILLING, PAYMENT), List.of(REPAYMENT, BILLING, PAYMENT),
				neutralProviders(), null);
		assertThat(((AcquisitionDecision.Stop) policy.selectNext(withProbability(done, 0.5))).stopReason())
			.isEqualTo(StopReason.ALL_PROVIDERS_ACQUIRED);
		assertThat(SimpleThresholdPolicy.entropyBits(0.5)).isCloseTo(1.0, within(1e-12));
		assertThat(SimpleThresholdPolicy.entropyBits(0.0)).isZero();
		assertThat(SimpleThresholdPolicy.entropyBits(0.11)).isCloseTo(0.4999, within(1e-3));
		assertThatThrownBy(() -> new SimpleThresholdPolicy(1.5, TestPolicies.importance()))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void overBudgetProvidersAreReportedAsSuch() {
		AcquisitionContext base = initial(neutralProviders(), null);
		AcquisitionContext context = new AcquisitionContext(base.observed(), 0.3, base.providers(),
				base.providers().subList(1, 3), List.of(), BigDecimal.ZERO, 0, null, new Budget(null, BigDecimal.ONE, null),
				base.providers().subList(0, 1), 0);
		AcquisitionDecision decision = new StaticImportancePolicy(TestPolicies.importance()).selectNext(context);
		assertThat(acquired(decision)).isEqualTo(PAYMENT);
		assertThat(decision.details().candidates()).filteredOn(c -> c.providerId().equals(REPAYMENT))
			.singleElement()
			.satisfies(c -> assertThat(c.status()).isEqualTo(DecisionDetails.OVER_BUDGET));
	}

	static AcquisitionContext withSeed(AcquisitionContext c, long seed) {
		return new AcquisitionContext(c.observed(), c.probability(), c.providers(), c.feasibleProviders(),
				c.attemptedProviders(), c.totalCost(), c.accumulatedSimulatedMs(), c.valueEstimate(), c.budget(),
				c.overBudgetProviders(), seed);
	}

	static AcquisitionContext withProbability(AcquisitionContext c, double probability) {
		return new AcquisitionContext(c.observed(), probability, c.providers(), c.feasibleProviders(),
				c.attemptedProviders(), c.totalCost(), c.accumulatedSimulatedMs(), c.valueEstimate(), c.budget(),
				c.overBudgetProviders(), c.randomSeed());
	}

}

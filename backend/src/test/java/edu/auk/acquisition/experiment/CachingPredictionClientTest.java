package edu.auk.acquisition.experiment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import edu.auk.acquisition.SharedFeatureConfig;
import edu.auk.acquisition.feature.FeatureConfiguration;
import edu.auk.acquisition.feature.ObservedFeatures;
import edu.auk.acquisition.prediction.Prediction;
import edu.auk.acquisition.prediction.PredictionClient;
import edu.auk.acquisition.prediction.ValueEstimate;

/**
 * The run cache must return exactly what the ML service would return, for every input that can
 * change a result, and must never mix model or reference versions.
 */
class CachingPredictionClientTest {

	static final FeatureConfiguration config = SharedFeatureConfig.CONFIG;

	/**
	 * A deterministic fake ML service whose every output depends on all of its inputs: the observed
	 * values, the mask, K, the candidate and the versions. EIG of a candidate does not depend on the
	 * other candidates, as in the real service.
	 */
	static class FakeService implements PredictionClient {

		String model = "model-a";
		String reference = "ref-a";
		final AtomicInteger predictions = new AtomicInteger();
		final AtomicInteger estimates = new AtomicInteger();
		final List<List<String>> requestedCandidates = new ArrayList<>();

		static double hash(Object... parts) {
			return Math.abs(java.util.Objects.hash(parts) % 1000) / 1000.0;
		}

		@Override
		public Prediction predict(ObservedFeatures observed) {
			predictions.incrementAndGet();
			return new Prediction(hash(observed.values(), model), model, config.version());
		}

		@Override
		public synchronized ValueEstimate estimateValue(ObservedFeatures observed, List<String> candidates,
				int sampleSize) {
			estimates.incrementAndGet();
			requestedCandidates.add(List.copyOf(candidates));
			return new ValueEstimate("knn-eig-v1", sampleSize, reference, model, hash(observed.values(), model),
					candidates.stream()
						.map(c -> new ValueEstimate.ProviderValue(c, hash(observed.values(), sampleSize, c, reference),
								hash(c, sampleSize), hash(c, observed.values())))
						.toList());
		}

	}

	/** Observed features of a record in an observation state (values differ per record). */
	static ObservedFeatures observed(int record, List<String> acquired) {
		Map<String, Double> values = new HashMap<>();
		for (String f : config.observedFeatures(acquired)) {
			values.put(f, (double) (record * 31 + f.hashCode() % 97));
		}
		return ObservedFeatures.of(values, config);
	}

	static List<List<String>> subsets(List<String> items) {
		List<List<String>> subsets = new ArrayList<>();
		for (int mask = 0; mask < (1 << items.size()); mask++) {
			List<String> s = new ArrayList<>();
			for (int i = 0; i < items.size(); i++) {
				if ((mask & (1 << i)) != 0) {
					s.add(items.get(i));
				}
			}
			subsets.add(s);
		}
		return subsets;
	}

	@Test
	void cachedResultsEqualDirectResultsForEveryStateCandidateSetAndK() {
		FakeService direct = new FakeService();
		FakeService behind = new FakeService();
		CachingPredictionClient cached = new CachingPredictionClient(behind);
		List<String> providers = config.providerIds();
		int comparisons = 0;
		for (int pass = 0; pass < 2; pass++) { // the second pass is served from the cache
			for (int record = 1; record <= 3; record++) {
				for (List<String> state : subsets(providers)) { // all 8 observation states
					ObservedFeatures o = observed(record, state);
					assertThat(cached.predict(o)).isEqualTo(direct.predict(o));
					List<String> feasible = providers.stream().filter(p -> !state.contains(p)).toList();
					for (List<String> candidates : subsets(feasible)) {
						if (candidates.isEmpty()) {
							continue;
						}
						for (int k : List.of(25, 100, 200)) {
							assertThat(cached.estimateValue(o, candidates, k))
								.isEqualTo(direct.estimateValue(o, candidates, k));
							comparisons++;
						}
					}
					// The candidate order of the request is kept.
					if (feasible.size() > 1) {
						List<String> reversed = new ArrayList<>(feasible).reversed();
						assertThat(cached.estimateValue(o, reversed, 100).values())
							.extracting(ValueEstimate.ProviderValue::providerId)
							.containsExactlyElementsOf(reversed);
					}
				}
			}
		}
		assertThat(comparisons).isEqualTo(2 * 3 * 19 * 3);
		// Each state was predicted once, and each (state, K, candidate) estimated at most once.
		assertThat(behind.predictions.get()).isEqualTo(3 * 8);
		int estimatedCandidates = behind.requestedCandidates.stream().mapToInt(List::size).sum();
		assertThat(estimatedCandidates).isEqualTo(3 * 12 * 3);
	}

	@Test
	void keysThatDifferInOneInputNeverShareAnEntry() {
		FakeService service = new FakeService();
		CachingPredictionClient cached = new CachingPredictionClient(service);
		ObservedFeatures a = observed(1, List.of());
		ObservedFeatures b = observed(2, List.of());
		ObservedFeatures acquired = observed(1, List.of("REPAYMENT_HISTORY"));

		cached.estimateValue(a, List.of("BILLING_HISTORY"), 100);
		cached.estimateValue(a, List.of("BILLING_HISTORY"), 100);
		assertThat(service.estimates.get()).isEqualTo(1);
		cached.estimateValue(a, List.of("BILLING_HISTORY"), 50); // other K
		cached.estimateValue(b, List.of("BILLING_HISTORY"), 100); // other values
		cached.estimateValue(a, List.of("PAYMENT_HISTORY"), 100); // other candidate
		cached.estimateValue(acquired, List.of("BILLING_HISTORY"), 100); // other mask
		assertThat(service.estimates.get()).isEqualTo(5);
		// Only the candidates not cached yet are requested.
		cached.estimateValue(a, List.of("REPAYMENT_HISTORY", "BILLING_HISTORY", "PAYMENT_HISTORY"), 100);
		assertThat(service.requestedCandidates.getLast()).containsExactly("REPAYMENT_HISTORY");

		cached.predict(a);
		cached.predict(b);
		cached.predict(acquired);
		cached.predict(a);
		assertThat(service.predictions.get()).isEqualTo(3);
	}

	@Test
	void aChangedModelOrReferenceStopsTheRunInsteadOfMixingVersions() {
		FakeService service = new FakeService();
		CachingPredictionClient cached = new CachingPredictionClient(service);
		cached.predict(observed(1, List.of()));
		cached.estimateValue(observed(1, List.of()), List.of("BILLING_HISTORY"), 100);
		assertThat(cached.versions()).isEqualTo(
				new CachingPredictionClient.Versions("model-a", config.version(), "ref-a", "knn-eig-v1"));

		service.reference = "ref-b";
		assertThatThrownBy(() -> cached.estimateValue(observed(2, List.of()), List.of("BILLING_HISTORY"), 100))
			.isInstanceOf(CachingPredictionClient.VersionChangedException.class)
			.hasMessageContaining("ref-b");
		service.reference = "ref-a";
		service.model = "model-b";
		assertThatThrownBy(() -> cached.predict(observed(3, List.of())))
			.isInstanceOf(CachingPredictionClient.VersionChangedException.class)
			.hasMessageContaining("model-b");
		// Entries made under the first versions are still served, never entries of other versions.
		assertThat(cached.predict(observed(1, List.of())).modelVersion()).isEqualTo("model-a");
	}

	@Test
	void estimatesMustUseTheModelOfThePredictions() {
		FakeService predictions = new FakeService();
		CachingPredictionClient cached = new CachingPredictionClient(new PredictionClient() {

			@Override
			public Prediction predict(ObservedFeatures observed) {
				return predictions.predict(observed);
			}

			@Override
			public ValueEstimate estimateValue(ObservedFeatures observed, List<String> candidates, int sampleSize) {
				ValueEstimate e = predictions.estimateValue(observed, candidates, sampleSize);
				return new ValueEstimate(e.method(), e.sampleSize(), e.referenceVersion(), "other-model",
						e.currentProbability(), e.values());
			}

		});
		cached.predict(observed(1, List.of()));
		assertThatThrownBy(() -> cached.estimateValue(observed(1, List.of()), List.of("BILLING_HISTORY"), 100))
			.isInstanceOf(CachingPredictionClient.VersionChangedException.class);
	}

}

package edu.auk.acquisition.experiment;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import edu.auk.acquisition.feature.ObservedFeatures;
import edu.auk.acquisition.prediction.Prediction;
import edu.auk.acquisition.prediction.PredictionClient;
import edu.auk.acquisition.prediction.ValueEstimate;

/**
 * Caches predictions and value estimates for one experiment run. Both are deterministic functions
 * of their inputs, and there are only eight observation states per record, so a run computes each
 * at most once instead of once per policy, scenario and replicate.
 *
 * <p>The key holds every input that can change a result: the observed values and mask (as the
 * sorted value map, so equal states have equal keys whatever the call order), the sample size
 * {@code K} and the candidate provider, and the method, model and reference versions are checked:
 * the first response fixes them for the run, and any later response with other versions fails the
 * unit instead of mixing versions. The expected information gain of a candidate does not depend on
 * the other candidates (each is sampled and scored separately by the ML service), so estimates are
 * cached per candidate and a request asks only for the candidates not cached yet.
 */
public class CachingPredictionClient implements PredictionClient {

	/** Model, reference and method versions seen in this run. */
	public record Versions(String modelVersion, String featureConfigVersion, String referenceVersion, String method) {
	}

	private record StateKey(Map<String, Double> values) {
	}

	private record EstimateKey(Map<String, Double> values, int sampleSize, String candidate) {
	}

	private record EstimateHeader(String method, int sampleSize, String referenceVersion, String modelVersion,
			double currentProbability) {
	}

	private record StateEstimateKey(Map<String, Double> values, int sampleSize) {
	}

	private final PredictionClient delegate;
	private final Map<StateKey, Prediction> predictions = new ConcurrentHashMap<>();
	private final Map<EstimateKey, ValueEstimate.ProviderValue> values = new ConcurrentHashMap<>();
	private final Map<StateEstimateKey, EstimateHeader> headers = new ConcurrentHashMap<>();
	private final AtomicReference<Prediction> firstPrediction = new AtomicReference<>();
	private final AtomicReference<EstimateHeader> firstEstimate = new AtomicReference<>();

	public CachingPredictionClient(PredictionClient delegate) {
		this.delegate = delegate;
	}

	private static Map<String, Double> key(ObservedFeatures observed) {
		// The mask is the key set of the observed values (ObservedFeatures keeps them consistent).
		return new TreeMap<>(observed.values());
	}

	@Override
	public Prediction predict(ObservedFeatures observed) {
		return predictions.computeIfAbsent(new StateKey(key(observed)), k -> checked(delegate.predict(observed)));
	}

	@Override
	public ValueEstimate estimateValue(ObservedFeatures observed, List<String> candidateProviders, int sampleSize) {
		Map<String, Double> state = key(observed);
		List<String> missing = candidateProviders.stream()
			.filter(c -> !values.containsKey(new EstimateKey(state, sampleSize, c)))
			.toList();
		StateEstimateKey headerKey = new StateEstimateKey(state, sampleSize);
		if (!missing.isEmpty() || !headers.containsKey(headerKey)) {
			ValueEstimate fresh = delegate.estimateValue(observed, missing.isEmpty() ? candidateProviders : missing,
					sampleSize);
			EstimateHeader header = checked(fresh);
			headers.putIfAbsent(headerKey, header);
			fresh.values().forEach(v -> values.putIfAbsent(new EstimateKey(state, sampleSize, v.providerId()), v));
		}
		EstimateHeader header = headers.get(headerKey);
		List<ValueEstimate.ProviderValue> result = new ArrayList<>();
		for (String candidate : candidateProviders) {
			ValueEstimate.ProviderValue value = values.get(new EstimateKey(state, sampleSize, candidate));
			if (value == null) {
				throw new IllegalStateException("The ML service returned no estimate for candidate " + candidate);
			}
			result.add(value);
		}
		return new ValueEstimate(header.method(), header.sampleSize(), header.referenceVersion(), header.modelVersion(),
				header.currentProbability(), result);
	}

	private Prediction checked(Prediction prediction) {
		Prediction first = firstPrediction.updateAndGet(f -> f == null ? prediction : f);
		if (!first.modelVersion().equals(prediction.modelVersion())
				|| !first.featureConfigVersion().equals(prediction.featureConfigVersion())) {
			throw new VersionChangedException("The model changed during the run: " + first.modelVersion() + "/"
					+ first.featureConfigVersion() + " became " + prediction.modelVersion() + "/"
					+ prediction.featureConfigVersion());
		}
		return prediction;
	}

	private EstimateHeader checked(ValueEstimate estimate) {
		EstimateHeader header = new EstimateHeader(estimate.method(), estimate.sampleSize(), estimate.referenceVersion(),
				estimate.modelVersion(), estimate.currentProbability());
		EstimateHeader first = firstEstimate.updateAndGet(f -> f == null ? header : f);
		if (!first.method().equals(header.method()) || !first.referenceVersion().equals(header.referenceVersion())
				|| !first.modelVersion().equals(header.modelVersion())) {
			throw new VersionChangedException("The value estimator changed during the run: " + first.method() + "/"
					+ first.referenceVersion() + "/" + first.modelVersion() + " became " + header.method() + "/"
					+ header.referenceVersion() + "/" + header.modelVersion());
		}
		Prediction prediction = firstPrediction.get();
		if (prediction != null && !prediction.modelVersion().equals(header.modelVersion())) {
			throw new VersionChangedException("Predictions use model " + prediction.modelVersion()
					+ " but estimates use model " + header.modelVersion());
		}
		return header;
	}

	/** The versions seen so far; fields are {@code null} until the first prediction or estimate. */
	public Versions versions() {
		Prediction p = firstPrediction.get();
		EstimateHeader e = firstEstimate.get();
		return new Versions(p == null ? null : p.modelVersion(), p == null ? null : p.featureConfigVersion(),
				e == null ? null : e.referenceVersion(), e == null ? null : e.method());
	}

	/** Thrown when the ML service reports other versions than earlier in the same run. */
	public static class VersionChangedException extends RuntimeException {

		public VersionChangedException(String message) {
			super(message);
		}

	}

}

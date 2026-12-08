package edu.auk.acquisition.policy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import edu.auk.acquisition.provider.ProviderMetadata;

/**
 * Simple interpretable early stop: while the current prediction is uncertain, query the next
 * provider of the static importance order; stop as soon as the prediction is certain enough.
 * Uncertainty is the binary entropy of the current probability in bits, {@code H(p)}, which is 1
 * at p = 0.5 and 0 at p = 0 or 1. The policy stops when {@code H(p) ≤ h}.
 *
 * <p>It uses no value estimate and no provider characteristics except feasibility, so it is the
 * obvious non-EIG rival of the adaptive policy: records that are uncertain at the start gain most
 * from acquisition (decision 001).
 */
public class SimpleThresholdPolicy extends OrderedPolicy {

	public static final String ID = "SIMPLE_THRESHOLD";

	static final String VERSION = "simple-threshold-v1";

	private final double entropyThresholdBits;

	private final StaticImportancePolicy order;

	/** @param entropyThresholdBits {@code h} in [0, 1]: continue while {@code H(p) > h} */
	public SimpleThresholdPolicy(double entropyThresholdBits, StaticImportanceSettings order) {
		if (!(entropyThresholdBits >= 0 && entropyThresholdBits <= 1)) {
			throw new IllegalArgumentException("entropyThresholdBits must be between 0 and 1");
		}
		this.entropyThresholdBits = entropyThresholdBits;
		this.order = new StaticImportancePolicy(order);
	}

	@Override
	public String id() {
		return ID;
	}

	@Override
	public String version() {
		return VERSION;
	}

	@Override
	public String description() {
		return String.format(Locale.ROOT, "While the prediction is uncertain (entropy above %s bits), queries the next"
				+ " provider of the fixed importance order; stops when it is certain enough", entropyThresholdBits);
	}

	@Override
	public Map<String, Object> parameters() {
		Map<String, Object> parameters = new LinkedHashMap<>();
		parameters.put("entropyThresholdBits", entropyThresholdBits);
		parameters.putAll(order.parameters());
		return parameters;
	}

	/** Binary entropy in bits. */
	static double entropyBits(double p) {
		if (p <= 0 || p >= 1) {
			return 0;
		}
		return -(p * Math.log(p) + (1 - p) * Math.log(1 - p)) / Math.log(2);
	}

	@Override
	public AcquisitionDecision selectNext(AcquisitionContext context) {
		double entropy = entropyBits(context.probability());
		if (!context.feasibleProviders().isEmpty() && entropy <= entropyThresholdBits) {
			return new AcquisitionDecision.Stop(StopReason.CONFIDENT_ENOUGH,
					String.format(Locale.ROOT,
							"The prediction %.4f is certain enough: entropy %.4f bits is not above the threshold %s",
							context.probability(), entropy, entropyThresholdBits),
					details(context, DecisionDetails.STOP, null));
		}
		return super.selectNext(context);
	}

	@Override
	List<ProviderMetadata> rank(AcquisitionContext context) {
		return order.rank(context);
	}

	@Override
	String reason(ProviderMetadata selected, AcquisitionContext context) {
		return String.format(Locale.ROOT, "The prediction %.4f is uncertain (entropy %.4f bits above %s); %s is next"
				+ " in the fixed importance order", context.probability(), entropyBits(context.probability()),
				entropyThresholdBits, selected.id());
	}

}

package edu.auk.acquisition.policy;

/**
 * Lower reference: never queries a provider, so the final prediction is the one made from the
 * initial information alone.
 */
public class InitialOnlyPolicy implements AcquisitionPolicy {

	public static final String ID = "INITIAL_ONLY";

	static final String VERSION = "initial-only-v1";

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
		return "Reference strategy: never queries a provider and keeps the prediction from the initial information";
	}

	@Override
	public AcquisitionDecision selectNext(AcquisitionContext context) {
		DecisionDetails details = new DecisionDetails(ID, VERSION, parameters(), DecisionDetails.STOP, null,
				DecisionDetails.unevaluated(context, null));
		return new AcquisitionDecision.Stop(StopReason.INITIAL_INFORMATION_ONLY,
				"This strategy uses only the initial information", details);
	}

}

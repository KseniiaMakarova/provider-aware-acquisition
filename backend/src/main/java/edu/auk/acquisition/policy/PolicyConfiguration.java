package edu.auk.acquisition.policy;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * A complete, self-contained description of how a session or experiment decides: the policy
 * family, its version, every parameter (defaults included) and the budget. It is stored with
 * every session, so later changes of presets or configuration files never change how a stored
 * session is continued or read.
 *
 * @param presetId   the preset it was made from, or {@code null}
 * @param family     the policy family, for example {@code ADAPTIVE} or {@code STATIC_IMPORTANCE}
 * @param version    version of the family's decision rule (for example {@code adaptive-v1})
 * @param parameters every parameter of the family, by name
 * @param budget     limits enforced for every policy alike; {@link Budget#NONE} for none
 */
public record PolicyConfiguration(String presetId, String family, String version, Map<String, Object> parameters,
		Budget budget) {

	public PolicyConfiguration {
		parameters = Collections.unmodifiableMap(new TreeMap<>(parameters == null ? Map.of() : parameters));
		budget = Budget.orNone(budget);
	}

	/** The same configuration, made from the given preset. */
	public PolicyConfiguration withPreset(String presetId) {
		return new PolicyConfiguration(presetId, family, version, parameters, budget);
	}

	/**
	 * A stable key of the decision behavior: family, version, parameters and budget, but not the
	 * preset name, so two configurations that decide alike have the same key (for example the
	 * repayment-first preset and the static importance policy with a one-call budget).
	 */
	public String key() {
		StringBuilder key = new StringBuilder(family).append('@').append(version);
		String settings = parameters.entrySet()
			.stream()
			.map(e -> e.getKey() + "=" + format(e.getValue()))
			.collect(Collectors.joining(","));
		String limits = budgetPart();
		if (!settings.isEmpty() || !limits.isEmpty()) {
			key.append('[').append(settings);
			if (!settings.isEmpty() && !limits.isEmpty()) {
				key.append(',');
			}
			key.append(limits).append(']');
		}
		return key.toString();
	}

	private String budgetPart() {
		StringBuilder b = new StringBuilder();
		if (budget.maxAttempts() != null) {
			b.append("maxAttempts=").append(budget.maxAttempts());
		}
		if (budget.maxCost() != null) {
			b.append(b.isEmpty() ? "" : ",").append("maxCost=").append(format(budget.maxCost()));
		}
		if (budget.maxSimulatedMs() != null) {
			b.append(b.isEmpty() ? "" : ",").append("maxSimulatedMs=").append(budget.maxSimulatedMs());
		}
		return b.toString();
	}

	private static String format(Object value) {
		if (value instanceof Number n) {
			return new BigDecimal(n.toString()).stripTrailingZeros().toPlainString();
		}
		if (value instanceof List<?> list) {
			return list.stream().map(PolicyConfiguration::format).collect(Collectors.joining("|", "(", ")"));
		}
		return String.valueOf(value);
	}

}

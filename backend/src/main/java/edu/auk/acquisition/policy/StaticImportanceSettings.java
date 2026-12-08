package edu.auk.acquisition.policy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import edu.auk.acquisition.feature.FeatureConfiguration;

/**
 * The versioned provider order of the static importance policy, read from a configuration file.
 * The order is derived offline from validation results, never from the record being assessed.
 *
 * @param order  every configured provider exactly once, most important first
 * @param source where the order comes from
 */
public record StaticImportanceSettings(String version, String description, List<String> order, String source) {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	public StaticImportanceSettings {
		order = List.copyOf(order);
	}

	public static StaticImportanceSettings load(Path path, FeatureConfiguration config) {
		Raw raw;
		try {
			raw = MAPPER.readValue(Files.readString(path), Raw.class);
		}
		catch (IOException | JacksonException e) {
			throw new IllegalArgumentException("Cannot read static importance settings " + path.toAbsolutePath(), e);
		}
		if (raw.policyVersion() == null || raw.policyVersion().isBlank() || raw.order() == null) {
			throw new IllegalArgumentException("Static importance settings need a policyVersion and an order");
		}
		if (raw.order().size() != config.providerIds().size()
				|| !new HashSet<>(raw.order()).equals(new HashSet<>(config.providerIds()))) {
			throw new IllegalArgumentException("The static importance order must list every configured provider once: "
					+ config.providerIds() + ", was " + raw.order());
		}
		return new StaticImportanceSettings(raw.policyVersion(), raw.description(), raw.order(), raw.source());
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Raw(String policyVersion, String description, List<String> order, String source) {
	}

}

package edu.auk.acquisition.scenario;

import java.time.Clock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import edu.auk.acquisition.config.AcquisitionProperties;
import edu.auk.acquisition.feature.FeatureConfiguration;

@Configuration(proxyBeanMethods = false)
class ScenarioConfig {

	private static final Logger log = LoggerFactory.getLogger(ScenarioConfig.class);

	/** The catalog; fails at startup if the default scenario is not selectable. */
	@Bean
	ScenarioCatalog scenarioCatalog(ScenarioRepository repository, AcquisitionProperties properties,
			FeatureConfiguration config, Clock clock) {
		ScenarioCatalog catalog = new ScenarioCatalog(repository, properties.defaultScenario(), config, clock);
		catalog.verifyDefault();
		catalog.selectable()
			.forEach(s -> log.info("Provider scenario {} ({}, seed {}){}", s.id(), s.kind(), s.scenario().seed(),
					s.id().equals(catalog.defaultId()) ? ", the default" : ""));
		return catalog;
	}

}

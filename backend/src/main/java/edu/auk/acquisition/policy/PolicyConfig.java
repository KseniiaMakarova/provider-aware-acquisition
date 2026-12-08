package edu.auk.acquisition.policy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import edu.auk.acquisition.config.AcquisitionProperties;
import edu.auk.acquisition.feature.FeatureConfiguration;

@Configuration(proxyBeanMethods = false)
class PolicyConfig {

	private static final Logger log = LoggerFactory.getLogger(PolicyConfig.class);

	@Bean
	PolicyCatalog policyCatalog(FeatureConfiguration config, AcquisitionProperties properties) {
		AdaptivePolicySettings adaptive = AdaptivePolicySettings.load(properties.adaptivePolicyConfigPath());
		StaticImportanceSettings importance = StaticImportanceSettings.load(properties.staticImportanceConfigPath(),
				config);
		log.info("Loaded adaptive policy settings {}: K={}, cost weight {}, latency weight {}", adaptive.version(),
				adaptive.sampleSize(), adaptive.costWeightBitsPerUnit(), adaptive.latencyWeightBitsPerSecond());
		log.info("Loaded static importance order {}: {}", importance.version(), importance.order());
		PolicyCatalog catalog = new PolicyCatalog(config, adaptive, importance);
		log.info("Policy presets: {}", catalog.presets().stream().map(PolicyCatalog.PolicyPreset::id).toList());
		return catalog;
	}

}

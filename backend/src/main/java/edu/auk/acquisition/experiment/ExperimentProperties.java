package edu.auk.acquisition.experiment;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the experiment runner, under {@code acquisition.experiments}.
 *
 * @param threads     units run in parallel; kept small so interactive sessions stay responsive
 * @param batchSize   units whose results are stored together; cancellation is checked between batches
 * @param maxUnits    largest run that can be started
 * @param retries     attempts of a unit when the ML service is temporarily unavailable
 * @param codeVersion version of the code (for example the Git commit), stored with every run
 */
@Validated
@ConfigurationProperties("acquisition.experiments")
public record ExperimentProperties(@Min(1) @Max(64) int threads, @Min(1) @Max(100_000) int batchSize,
		@Min(1) int maxUnits, @Min(1) @Max(10) int retries, @NotBlank String codeVersion) {
}

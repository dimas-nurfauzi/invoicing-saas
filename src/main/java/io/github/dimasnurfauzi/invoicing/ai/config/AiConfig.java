package io.github.dimasnurfauzi.invoicing.ai.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AiProperties.class, OllamaProperties.class})
public class AiConfig {}

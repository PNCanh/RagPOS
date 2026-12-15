package com.ragpos.product_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.TaskManagementConfigUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest(properties = {
		"server.port=0",
		"management.endpoint.health.group.readiness.include=readinessState",
		"spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration"
})
@ActiveProfiles("test")
class ProductServiceApplicationTests {

	@MockitoBean
	JdbcClient jdbcClient;

	@MockitoBean
	PlatformTransactionManager transactionManager;

	@Autowired
	private ApplicationContext applicationContext;

	@Autowired
	private Environment environment;

	@Test
	void contextLoadsInIsolatedTestEnvironmentWithoutRealDatabase() {
		assertNotNull(applicationContext);
		assertNotNull(applicationContext.getBean(ProductServiceApplication.class));
		assertEquals("product-service", environment.getProperty("spring.application.name"));
		assertEquals("true", environment.getProperty("management.endpoint.health.probes.enabled"));
		assertTrue(applicationContext.containsBean(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME));
	}

	@Test
	void runtimeConfigurationSupportsDefaultLocalPortAndServerPortOverride() {
		YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
		yaml.setResources(new ClassPathResource("application.yaml"));
		Properties runtimeProps = yaml.getObject();
		assertNotNull(runtimeProps);
		assertEquals("readinessState,db", runtimeProps.getProperty("management.endpoint.health.group.readiness.include"));

		StandardEnvironment defaultEnv = new StandardEnvironment();
		defaultEnv.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
		defaultEnv.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
		defaultEnv.getPropertySources().addLast(new PropertiesPropertySource("runtimeYaml", runtimeProps));
		assertEquals("8086", defaultEnv.getProperty("server.port"));

		StandardEnvironment overrideEnv = new StandardEnvironment();
		overrideEnv.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
		overrideEnv.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
		overrideEnv.getPropertySources().addFirst(new MapPropertySource("override", Map.of("SERVER_PORT", "9099")));
		overrideEnv.getPropertySources().addLast(new PropertiesPropertySource("runtimeYaml", runtimeProps));
		assertEquals("9099", overrideEnv.getProperty("server.port"));
	}

}

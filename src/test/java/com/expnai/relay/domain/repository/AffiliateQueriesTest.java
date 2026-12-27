package com.expnai.relay.domain.repository;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import java.lang.reflect.Method;
import java.util.List;

import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.Entity;

/** Reads the written queries against the real entities without a database, as the app does when it starts. */
class AffiliateQueriesTest {

	@Test
	void theWrittenQueriesAreValid() throws Exception {
		StandardServiceRegistryBuilder settings = new StandardServiceRegistryBuilder()
				.applySetting("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
				.applySetting("hibernate.boot.allow_jdbc_metadata_access", "false");
		MetadataSources sources = new MetadataSources(settings.build());
		var scanner = new ClassPathScanningCandidateComponentProvider(false);
		scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
		for (var bean : scanner.findCandidateComponents("com.expnai.relay.domain.entity")) {
			sources.addAnnotatedClass(Class.forName(bean.getBeanClassName()));
		}
		try (SessionFactory factory = sources.buildMetadata().buildSessionFactory()) {
			factory.inSession(session -> {
				for (Class<?> repository : List.of(RelayAffiliateCreatorRepository.class, RelayOrderRepository.class)) {
					for (Method method : repository.getDeclaredMethods()) {
						Query query = method.getAnnotation(Query.class);
						if (query == null || query.nativeQuery()) {
							continue;
						}
						assertDoesNotThrow(() -> method.isAnnotationPresent(Modifying.class)
								? session.createMutationQuery(query.value())
								: session.createQuery(query.value(), Object.class), method.getName());
					}
				}
			});
		}
	}
}

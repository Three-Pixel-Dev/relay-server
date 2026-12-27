package com.expnai.relay.features.subscription.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class RequiresPlanWebConfig implements WebMvcConfigurer {

	private final RequiresPlanInterceptor interceptor;

	public RequiresPlanWebConfig(RequiresPlanInterceptor interceptor) {
		this.interceptor = interceptor;
	}

	@Override
	public void addInterceptors(InterceptorRegistry registry) {
		registry.addInterceptor(interceptor);
	}
}

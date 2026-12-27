package com.expnai.relay.features.subscription.web;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
public class RequiresPlanInterceptor implements HandlerInterceptor {

	private final SubscriptionAccessService subscriptionAccess;

	public RequiresPlanInterceptor(SubscriptionAccessService subscriptionAccess) {
		this.subscriptionAccess = subscriptionAccess;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		if (!(handler instanceof HandlerMethod method)) {
			return true;
		}
		RequiresPlan annotation = method.getMethodAnnotation(RequiresPlan.class);
		if (annotation == null) {
			return true;
		}
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (!(authentication != null && authentication.getPrincipal() instanceof RelayUserPrincipal principal)) {
			return true;
		}
		subscriptionAccess.requireActivePlan(principal.getId(), annotation.message());
		return true;
	}
}

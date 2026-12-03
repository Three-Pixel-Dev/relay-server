package com.expnai.relay.common.logging;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Emits one concise line per API request under {@code com.expnai.relay.trace.api}
 * showing whether the API succeeded or failed, the HTTP status, method, path, and latency.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ApiRequestLoggingFilter extends OncePerRequestFilter {

	private static final Logger API = LoggerFactory.getLogger("com.expnai.relay.trace.api");

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		if (!API.isDebugEnabled()) {
			return true;
		}
		String method = request.getMethod();
		if ("OPTIONS".equalsIgnoreCase(method)) {
			return true;
		}
		String path = request.getRequestURI();
		return path == null || !path.startsWith("/api/");
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {
		long startNanos = System.nanoTime();
		boolean threw = false;
		try {
			filterChain.doFilter(request, response);
		}
		catch (Throwable ex) {
			threw = true;
			throw ex;
		}
		finally {
			long ms = (System.nanoTime() - startNanos) / 1_000_000L;
			int status = threw && response.getStatus() < 400 ? 500 : response.getStatus();
			String outcome = (!threw && status < 400) ? "OK" : "FAIL";
			API.debug("[api] {} {} {} {} ({}ms)", outcome, status, request.getMethod(), request.getRequestURI(), ms);
		}
	}
}

/*
 * Copyright 2018 Eternita
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.frontcache.guard.lab;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.frontcache.core.Cidr;
import org.frontcache.core.RequestContext;
import org.frontcache.guard.PredicateUndecided;
import org.frontcache.reqlog.RequestLogLine;

/**
 * A request built from one line of the request log, for the guard to evaluate.
 *
 * <p><b>It answers only what the line holds, and throws {@link PredicateUndecided#NOT_RECORDED} for everything else</b> -
 * every other header, cookies, the edge token, the content a live list had. An ordinary request asked for a cookie it
 * has not says "none", and {@code !cookie:session} would then match every line of the log, with a confident number
 * beside it. {@code ReplayUndecidedTest} holds every predicate the factory builds to this; a new getter a predicate
 * reads belongs here.
 *
 * <p>What the url column holds depends on who wrote the line: a request that went through the cache has the cache key -
 * the scheme, host and port that arrived; one a guard rule or a plugin answered has the host and no scheme; and a
 * {@code direct} one (a POST, a dynamic URL) has the <b>origin's</b> url, so neither its scheme nor its host is the
 * visitor's. Its path and query always are.
 */
final class ReplayContext extends RequestContext {

	private static final long serialVersionUID = 1L;

	private final transient RequestLogLine line;
	private final transient LabHome home;
	private final boolean listsNow;

	private final String scheme; // null - not in the line
	private final String host;   // null - not in the line
	private final int port;      // 0 - not in the line
	private final String uri;
	private final String query;
	private final String address; // null - none, or not in the line

	private transient HttpServletRequest request;

	/** @param listsNow read {@code conf/lists/} as they are today */
	ReplayContext(RequestLogLine line, LabHome home, boolean listsNow) {
		this.line = line;
		this.home = home;
		this.listsNow = listsNow;

		String url = line.url();
		String scheme = url.startsWith("https://") ? "https" : url.startsWith("http://") ? "http" : null;
		String rest = (null == scheme) ? url : url.substring(scheme.length() + 3);
		int path = endOfHost(rest);
		String authority = rest.substring(0, path);
		String pathAndQuery = rest.substring(path);
		int mark = pathAndQuery.indexOf('?');
		this.uri = (-1 == mark) ? pathAndQuery : pathAndQuery.substring(0, mark);
		this.query = (-1 == mark) ? "" : pathAndQuery.substring(mark);

		// the origin's, on a request passed to it past the cache
		boolean originUrl = null != scheme && !line.cacheable();
		int portAt = authority.lastIndexOf(':');
		boolean hasPort = null != scheme && -1 < portAt && portAt < authority.length() - 1
				&& (portAt == authority.indexOf(':') || ']' == authority.charAt(portAt - 1) || 7 < colons(authority))
				&& authority.substring(portAt + 1).chars().allMatch(c -> '0' <= c && c <= '9') && authority.length() - portAt <= 6;
		this.scheme = originUrl ? null : scheme;
		this.host = (originUrl || authority.isEmpty()) ? null : hasPort ? authority.substring(0, portAt) : authority;
		this.port = (originUrl || null == scheme) ? 0
				: hasPort ? Integer.parseInt(authority.substring(portAt + 1)) : "https".equals(scheme) ? 443 : 80;

		this.address = line.layout().isReplayable() ? line.resolvedAddress() : canonical(line.clientIp());

		setRequestType(line.requestType());
		setRequestId(line.requestId());
		setRequestURI(uri);
		setRequestQueryString(query);
		if (null != line.clientType())
			setVisitorType((null != line.visitorType()) ? line.visitorType() : line.clientType(), line.clientType());
		setClientTypeRule(line.clientTypeRule());
	}

	private static int endOfHost(String rest) {
		for (int i = 0; i < rest.length(); i++)
			if ('/' == rest.charAt(i) || '?' == rest.charAt(i))
				return i;
		return rest.length();
	}

	private static long colons(String text) {
		return text.chars().filter(c -> ':' == c).count();
	}

	/** The header-derived column as the resolver writes an address, or null when it is not one (a list, a name). */
	private static String canonical(String text) {
		if (null == text)
			return null;
		java.net.InetAddress address = Cidr.parseAddress(text);
		return (null == address) ? null : address.getHostAddress();
	}

	RequestLogLine line() {
		return line;
	}

	/** Whom the report names: the address the rules were given, else the one the log has. */
	String client() {
		return (null != address) ? address : (null != line.clientIp()) ? line.clientIp() : "-";
	}

	private static <T> T recorded(T value) {
		if (null == value)
			throw PredicateUndecided.NOT_RECORDED;
		return value;
	}

	// ---- what a predicate reads --------------------------------------------------

	@Override
	public String getFrontCacheHost() {
		return recorded(host);
	}

	@Override
	public String getFrontCacheProtocol() {
		return recorded(scheme);
	}

	@Override
	public String getPublicHost() {
		return home.publicHost();
	}

	/** The override the home configures; else what the line says - the engine reads X-Forwarded-Proto, which Jetty did too. */
	@Override
	public String getPublicProtocol() {
		return (null != home.publicScheme()) ? home.publicScheme() : recorded(scheme);
	}

	@Override
	public String getFrontCacheHttpPort() {
		return home.httpPort();
	}

	@Override
	public String getFrontCacheHttpsPort() {
		return home.httpsPort();
	}

	@Override
	public String getUserAgent() {
		return line.userAgent();
	}

	@Override
	public String getClientIP() {
		return line.clientIp();
	}

	/**
	 * The address {@code client-ip:} and {@code rate:} read. In a log since 2.18.0 the one they read on the node - none,
	 * when it resolved none; in an older one the header-derived column, which the report says.
	 */
	@Override
	public String getResolvedClientIP() {
		return line.layout().isReplayable() ? address : recorded(address);
	}

	@Override
	public String getClientType() {
		return recorded(super.getClientType());
	}

	@Override
	public boolean isEdgeTokenValid() {
		throw PredicateUndecided.NOT_RECORDED;
	}

	@Override
	public java.util.Set<String> getCookieNames() {
		throw PredicateUndecided.NOT_RECORDED;
	}

	@Override
	public java.util.List<String> getCookieValues(String name) {
		throw PredicateUndecided.NOT_RECORDED;
	}

	/** None is the engine's own "no value" - except in a log from before the column. */
	@Override
	public String getTlsFingerprint() {
		if (!line.layout().hasFingerprint())
			throw PredicateUndecided.NOT_RECORDED;
		return line.tlsFingerprint();
	}

	@Override
	public void requireRecorded(String what) {
		boolean known = switch (what) {
			case RECORDED_LIVE_LIST -> listsNow;
			case RECORDED_STATUS -> line.layout().isReplayable();
			default -> false;
		};
		if (!known)
			throw PredicateUndecided.NOT_RECORDED;
	}

	// ---- what settles a deferred count --------------------------------------------

	@Override
	public boolean isFallbackUsed() {
		return !line.success();
	}

	/**
	 * {@code count-if=miss}: a {@code dynamic} line of a request that went through the cache. An upper bound - the log
	 * does not say a page is one the cache never keeps for this visitor, which the node does not count.
	 */
	@Override
	public boolean isToplevelMiss() {
		return line.cacheable() && "dynamic".equals(line.disposition()) && 0 < line.lengthBytes();
	}

	/** {@code cost=origin-time}: the node's whole time on a request it took to the origin - a little more than the origin's. */
	@Override
	public long closeOriginTime() {
		return "dynamic".equals(line.disposition()) ? line.runtimeMillis() : 0;
	}

	@Override
	public HttpServletResponse getResponse() {
		int status = (0 < line.status()) ? line.status() : -1;
		return proxy(HttpServletResponse.class, (proxy, method, args) -> switch (method.getName()) {
			case "getStatus" -> status;
			case "isCommitted" -> true;
			default -> throw new UnsupportedOperationException(method.getName());
		});
	}

	// ---- the servlet request ------------------------------------------------------

	@Override
	public HttpServletRequest getRequest() {
		if (null == request)
			request = proxy(HttpServletRequest.class, (proxy, method, args) -> switch (method.getName()) {
				case "getMethod" -> recorded(line.method());
				case "getServerPort" -> recorded((0 == port) ? null : port);
				case "getHeader" -> {
					if ("User-Agent".equalsIgnoreCase((String) args[0]))
						yield line.userAgent();
					throw PredicateUndecided.NOT_RECORDED;
				}
				default -> throw PredicateUndecided.NOT_RECORDED;
			});
		return request;
	}

	private static <T> T proxy(Class<T> type, InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(ReplayContext.class.getClassLoader(), new Class<?>[] { type }, handler));
	}
}

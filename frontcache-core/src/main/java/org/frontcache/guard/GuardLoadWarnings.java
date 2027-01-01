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
package org.frontcache.guard;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.frontcache.core.ClientIpResolver;
import org.frontcache.guard.ratelimit.RateLimitPredicate;

/** What a load says of rules it keeps, each a function of the rules - see {@link GuardRuleEngine#loadWarnings}. */
final class GuardLoadWarnings {

	private GuardLoadWarnings() {
	}

	/**
	 * A rule whose name the request log's guard column cannot write as it is ({@link GuardRule#getLogName}). Not
	 * refused: the name is the rule's identity everywhere else (the console, the failed-requests reason, the events),
	 * and renaming it renames the metric - so only the column rewrites it.
	 */
	static void rewrittenLogNames(List<GuardRule> rules, List<String> warnings)
	{
		for (GuardRule rule : rules)
			if (rule.isLogNameRewritten())
				warnings.add("Guard rule '" + rule.getName() + "' is written as '" + rule.getLogName()
						+ "' in the request log's guard column - a name without white space, '\"', ',' or '\\' reads the same in both");
	}

	/**
	 * Rate limiting behind a reverse proxy with no trusted proxies configured keys EVERY request on
	 * the proxy's own address - which in the documented deployment (TLS terminated upstream,
	 * proxied to 127.0.0.1) is one address for the whole site, so the first request over the limit
	 * takes everyone down with it. Warn loudly rather than refuse: the pipeline's stance is that a
	 * guard misconfiguration must degrade to "Frontcache as usual", not to an outage.
	 */
	static void perClientWithoutTrustedProxies(List<GuardRule> rules, List<String> warnings)
	{
		for (GuardRule rule : rules)
			if (isPerClient(rule))
			{
				warnings.add("Guard rule '" + rule.getName() + "' rate-limits per client IP, but "
						+ ClientIpResolver.TRUSTED_PROXIES_PROPERTY + " is empty, so the limiter keys on the socket"
						+ " peer and ignores every forwarding header. That is correct only if clients connect to"
						+ " this node DIRECTLY - behind nginx/a CDN it counts the whole site as one client."
						+ " Set " + ClientIpResolver.TRUSTED_PROXIES_PROPERTY + " to the proxy's address.");
				return;
			}
	}

	/** @return true for a rule that counts or paces per client address - a {@code rate:} predicate, or {@code pace:} */
	static boolean isPerClient(GuardRule rule)
	{
		if (GuardAction.Type.PACE == rule.getAction().getType())
			return true;
		for (GuardPredicate predicate : rule.getPredicates())
			if (predicate instanceof RateLimitPredicate)
				return true;
		return false;
	}

	/**
	 * A score no rule reads (ideas O3): accepted - adding the signals first and watching their hits is how a score is
	 * built - but said, once per load, since a score nobody reads decides nothing.
	 */
	static void unreadScores(List<GuardRule> rules, List<String> warnings)
	{
		Set<String> read = new HashSet<String>();
		for (GuardRule rule : rules)
			read.addAll(rule.getReadScores());
		Set<String> warned = new HashSet<String>();
		for (GuardRule rule : rules)
		{
			String fed = rule.getAction().getScoreName();
			if (null != fed && !read.contains(fed) && warned.add(fed))
				warnings.add("Guard score '" + fed + "' is added to (rule '" + rule.getName() + "') but read by no rule - it"
						+ " decides nothing until a rule below its signals reads it: score:" + fed + ">=<n>");
		}
	}

	/** What a page that was read holds that will not work, and a trap that answers with one. */
	static void pages(List<GuardRule> rules, List<String> warnings)
	{
		for (GuardRule rule : rules)
			for (GuardPage page : rule.getPages())
			{
				if (null != page.getProblem())
					continue;
				for (String warning : page.getWarnings())
					warnings.add("Guard rule '" + rule.getName() + "': " + warning);
				if (rule.isTrap())
					warnings.add("Guard rule '" + rule.getName() + "' is a trap answering with " + page + " - a trap's answer"
							+ " should look like nothing is there; a page tells the scanner it was caught");
			}
	}
}

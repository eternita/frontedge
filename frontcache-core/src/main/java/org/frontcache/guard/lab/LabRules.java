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

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.frontcache.core.RequestContext;
import org.frontcache.guard.ExtPredicate;
import org.frontcache.guard.GuardAction;
import org.frontcache.guard.GuardConfigException;
import org.frontcache.guard.GuardOutcome;
import org.frontcache.guard.GuardPredicate;
import org.frontcache.guard.GuardPredicateFactory;
import org.frontcache.guard.GuardRule;
import org.frontcache.guard.GuardRuleEngine;
import org.frontcache.guard.PredicateUndecided;
import org.frontcache.guard.ratelimit.GuardPaceRegistry;
import org.frontcache.guard.ratelimit.GuardRateLimiterRegistry;
import org.frontcache.guard.ratelimit.RateKey;
import org.frontcache.guard.ratelimit.RateLimitPredicate;
import org.frontcache.guard.ratelimit.RateLimitSpec;
import org.frontcache.plugin.host.PluginEndpoints;

/**
 * A rules file loaded to be replayed: the engine's own {@link GuardRuleEngine}, whose predicates are each wrapped to
 * hear of an answer the log cannot give - which rule, and on what. The wrapper changes no answer, except where the
 * operator assumed one ({@link Assumptions}) and the log has none.
 */
final class LabRules {

	/** {@code --assume '<predicate>=true|false'}: what the operator says of what the log does not hold. */
	static final class Assumptions {

		private final Map<String, Boolean> answers = new LinkedHashMap<>();
		private final Set<String> read = new TreeSet<>();

		Assumptions(List<String> given) {
			for (String each : given) {
				int eq = each.lastIndexOf('=');
				String value = (-1 == eq) ? "" : each.substring(eq + 1).trim();
				if (!"true".equals(value) && !"false".equals(value))
					throw new LabException("--assume takes '<predicate>=true' or '<predicate>=false', not '" + each + "'");
				String predicate;
				try {
					GuardPredicate parsed = GuardPredicateFactory.parse(each.substring(0, eq));
					if (parsed instanceof RateLimitPredicate || null != parsed.readsScore())
						throw new LabException("--assume is for what a log does not hold - a rate: or score: is computed, in '" + each
								+ "'");
					predicate = parsed.describe();
				} catch (GuardConfigException e) {
					throw new LabException("--assume '" + each + "': " + e.getMessage());
				}
				boolean answer = Boolean.parseBoolean(value);
				boolean negated = predicate.startsWith("!");
				answers.put(negated ? predicate.substring(1) : predicate, negated != answer);
			}
		}

		/** @return what is assumed of the predicate, or null */
		private Boolean of(String predicate) {
			boolean negated = predicate.startsWith("!");
			String positive = negated ? predicate.substring(1) : predicate;
			Boolean answer = answers.get(positive);
			if (null == answer)
				return null;
			read.add(positive);
			return negated != answer;
		}

		Map<String, Boolean> answers() {
			return Collections.unmodifiableMap(answers);
		}

		/** Those no rule asks about - a typing mistake that would otherwise pass for an assumption made. */
		List<String> unread() {
			return answers.keySet().stream().filter(predicate -> !read.contains(predicate)).toList();
		}
	}

	/** One rule, and what the replay saw of it. */
	static final class Watched {

		/** the rule as parsed, and as the engine runs it */
		GuardRule source;
		GuardRule rule;
		final ClientTally clients = new ClientTally();
		final Map<String, Long> undecidedOn = new TreeMap<>();
		final Map<String, Long> had = new TreeMap<>();
		long undecided;
		long ofIncludes;
		long belowUndecidedAllow;
		long held;
		long heldMillis;

		private long hits;
		private boolean undecidedNow;
		private List<GuardPredicate> predicates;
		private boolean topLevelOnly;

		/** A predicate had no answer: the rule is undecided - unless another of its conditions is decidedly false. */
		private void undecided(ReplayContext request, GuardPredicate asked, String on) {
			if (topLevelOnly && !request.line().isTopLevel())
				return;
			for (GuardPredicate other : predicates) {
				if (other == asked || other instanceof RateLimitPredicate)
					continue;
				try {
					if (!((Recorded) other).ask(request))
						return;
				} catch (PredicateUndecided e) {
					// no answer either
				}
			}
			undecidedNow = true;
			undecided++;
			undecidedOn.merge(on, 1L, Long::sum);
		}

		RateLimitSpec rate() {
			for (GuardPredicate predicate : predicates)
				if (predicate instanceof RateLimitPredicate rate)
					return rate.getSpec();
			return null;
		}
	}

	/** A predicate as the file has it, whose missing answers are heard of. */
	private static final class Recorded implements GuardPredicate {

		private final GuardPredicate predicate;
		private final Boolean assumed;
		private final Watched watched;

		Recorded(GuardPredicate predicate, Boolean assumed, Watched watched) {
			this.predicate = predicate;
			this.assumed = assumed;
			this.watched = watched;
		}

		private boolean ask(RequestContext context) {
			try {
				return predicate.test(context);
			} catch (PredicateUndecided e) {
				// "no value" is the engine's own answer about this request, and the log's: nothing to assume
				if (null == assumed || PredicateUndecided.NO_VALUE == e)
					throw e;
				return assumed;
			}
		}

		@Override
		public boolean test(RequestContext context) {
			try {
				return ask(context);
			} catch (PredicateUndecided e) {
				if (PredicateUndecided.NO_VALUE != e && context instanceof ReplayContext request)
					watched.undecided(request, this, predicate.describe());
				throw e;
			}
		}

		@Override
		public String describe() {
			return predicate.describe();
		}

		@Override
		public ExtPredicate pluginPredicate() {
			return predicate.pluginPredicate();
		}

		@Override
		public boolean mayHaveNoAnswer() {
			return predicate.mayHaveNoAnswer();
		}

		@Override
		public boolean isFingerprintExemption() {
			return predicate.isFingerprintExemption();
		}

		@Override
		public boolean namesAddress(String address) {
			return predicate.namesAddress(address);
		}

		@Override
		public String readsScore() {
			return predicate.readsScore();
		}
	}

	/** The rule's {@code rate:} - still one, which is what the engine binds and reads last. */
	private static final class RecordedRate extends RateLimitPredicate {

		private final Watched watched;

		RecordedRate(RateLimitPredicate rate, Watched watched) {
			super(rate);
			this.watched = watched;
		}

		@Override
		public boolean test(RequestContext context) {
			try {
				return super.test(context);
			} catch (PredicateUndecided e) {
				if (context instanceof ReplayContext request)
					watched.undecided(request, this, isKeyRecorded(getSpec().getKey(), request) ? "count-if=" + getSpec().getCountIf()
							: "key=" + getSpec().getKey());
				throw e;
			}
		}
	}

	private static boolean isKeyRecorded(RateKey key, RequestContext request) {
		try {
			key.keyOf(request);
			return true;
		} catch (PredicateUndecided e) {
			return false;
		}
	}

	/** What a {@code pace:} schedules by, asked as a condition - its schedule is read outside any. */
	private static GuardPredicate paceKey(RateKey key) {
		return new GuardPredicate() {
			@Override
			public boolean test(RequestContext context) {
				key.keyOf(context);
				return true;
			}

			@Override
			public String describe() {
				return "key=" + key;
			}
		};
	}

	/** A line of the file that did not load. */
	record Refused(int line, String reason) {
	}

	/** One request's evaluation. */
	record Answer(GuardOutcome outcome, Object pendingCounts) {

		/** {@code rejected}, {@code redirected} or {@code challenged}; null when the request would be served. */
		String refusal() {
			return outcome.isTerminal() ? outcome.getAction().getDisposition() : null;
		}
	}

	private static final Pattern REFUSED = Pattern.compile("guard-rules\\.conf:(\\d+): (.*)", Pattern.DOTALL);

	private final GuardRuleEngine engine;
	private final List<Watched> rules = new ArrayList<>();
	private final List<Refused> refused = new ArrayList<>();
	private final List<String> warnings = new ArrayList<>();

	/**
	 * Loads the file with counters of its own: the registries the engine binds them in are this process's, so they are
	 * emptied first - each loaded file, and each alignment of one, keeps the counters it was bound to.
	 */
	LabRules(String content, LabHome home, Assumptions assumptions) {
		GuardRateLimiterRegistry.reset();
		GuardPaceRegistry.reset();
		Map<GuardRule, Watched> watched = new IdentityHashMap<>();
		this.engine = GuardRuleEngine.forReplay(home.maxUriLength(), content, rule -> {
			Watched each = watch(rule, assumptions);
			watched.put(each.rule, each);
			return each.rule;
		}, provider -> home.signsPasses() ? new PluginEndpoints.Challenge("lab", Set.of()) : null);

		for (GuardRule rule : engine.getRules())
			rules.add(watched.get(rule));
		for (String problem : engine.getLoadProblems()) {
			Matcher line = REFUSED.matcher(problem);
			if (line.matches())
				refused.add(new Refused(Integer.parseInt(line.group(1)), line.group(2)));
			else
				warnings.add(problem);
		}
	}

	private static Watched watch(GuardRule rule, Assumptions assumptions) {
		Watched watched = new Watched();
		List<GuardPredicate> predicates = new ArrayList<>();
		boolean topLevelRate = false;
		RateLimitPredicate counted = null;
		for (GuardPredicate predicate : rule.getPredicates())
			if (predicate instanceof RateLimitPredicate rate) {
				counted = new RecordedRate(rate, watched);
				topLevelRate = rate.getSpec().isToplevelOnly();
			} else
				predicates.add(new Recorded(predicate, assumptions.of(predicate.describe()), watched));
		GuardAction action = rule.getAction();
		if (GuardAction.Type.PACE == action.getType())
			predicates.add(new Recorded(paceKey(action.getPace().getKey()), null, watched));
		if (null != counted)
			predicates.add(counted); // last, as the parser puts it: it counts what the rest matched

		watched.source = rule;
		watched.rule = new GuardRule(rule.getName(), predicates, action, rule.isDryRun(), rule.isOnErrorAllow(), rule.isTrap());
		watched.predicates = predicates;
		watched.topLevelOnly = topLevelRate || rule.isTrap() || switch (action.getType()) {
			case SCORE, MARK, DELAY, PACE, CHALLENGE -> true;
			default -> false;
		};
		return watched;
	}

	/**
	 * Evaluates the request as the node would, on the clock the caller set, and counts what each rule did.
	 *
	 * @param had what became of the request - {@code served}, or the disposition it was refused with
	 */
	Answer evaluate(ReplayContext request, String had) {
		for (Watched watched : rules)
			watched.undecidedNow = false;

		GuardOutcome outcome = engine.evaluate(request);

		boolean allowUndecided = false;
		for (Watched watched : rules) {
			long hits = watched.rule.getHits();
			if (hits != watched.hits) {
				watched.hits = hits;
				watched.clients.add(request);
				watched.had.merge(had, 1L, Long::sum);
				if (!request.line().isTopLevel())
					watched.ofIncludes++;
				if (allowUndecided)
					watched.belowUndecidedAllow++;
				if (watched.rule.isDryRun())
					hold(watched, outcome.dryRunHoldMillis(watched.rule, request));
			}
			allowUndecided |= watched.undecidedNow && GuardAction.Type.ALLOW == watched.rule.getAction().getType()
					&& !watched.rule.isDryRun();
			if (watched.rule == outcome.getHoldRule())
				hold(watched, outcome.getHoldMillis());
		}
		// taken off the context: another alignment evaluates the same one
		return new Answer(outcome, request.remove(RequestContext.GUARD_PENDING_COUNTS));
	}

	private static void hold(Watched watched, long millis) {
		if (0 < millis) {
			watched.held++;
			watched.heldMillis += millis;
		}
	}

	List<Watched> rules() {
		return rules;
	}

	List<Refused> refused() {
		return refused;
	}

	List<String> warnings() {
		return warnings;
	}

	/** Whether a rule could not be decided on the last request evaluated. */
	boolean isUndecided() {
		for (Watched watched : rules)
			if (watched.undecidedNow)
				return true;
		return false;
	}

	boolean counts() {
		return rules.stream().anyMatch(watched -> null != watched.rate());
	}
}

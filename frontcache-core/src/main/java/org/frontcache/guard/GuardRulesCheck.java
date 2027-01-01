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

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.frontcache.FCConfig;
import org.frontcache.bots.VisitorTypes;
import org.frontcache.core.ClientIpResolver;
import org.frontcache.core.EdgeToken;
import org.frontcache.core.EvidenceCookies;
import org.frontcache.core.TlsFingerprint;
import org.frontcache.guard.RulesCheck.Line;
import org.frontcache.guard.RulesCheck.Place;
import org.frontcache.guard.ratelimit.GuardRateLimiterRegistry;
import org.frontcache.guard.ratelimit.RateLimitPredicate;
import org.frontcache.plugin.host.PluginEndpoints;
import org.frontcache.plugin.host.PluginPredicates;

/**
 * A candidate {@code guard-rules.conf} read as a load reads it, and nothing loaded: no rule swapped, no counter bound or
 * moved, no list published, no file written. The one line loop of every check - a node's ({@code set-config},
 * {@code validate-config}), one with a node's {@code conf/} and no node, and one with neither - which differ in what they
 * can ask, and so in what they have to say they did not.
 */
public final class GuardRulesCheck {

	private static final Pattern CLIENT_TYPE = Pattern.compile("client-type\\s*:\\s*([^;|\\s]+)");

	private final Place place;
	private final GuardRuleEngine engine;
	private final VisitorTypes types;
	private final StandInFiles standIns;
	private final AnyHost anyHost;
	private final CheckedFiles files = new CheckedFiles();

	/** by line, for the errors found only once every line is read */
	private final List<Map.Entry<Integer, String>> errors = new ArrayList<>();
	private final Set<String> notChecked = new LinkedHashSet<>();
	private final Map<GuardRule, Line> rules = new LinkedHashMap<>();
	private List<String> hostsNamed = List.of();

	private GuardRulesCheck(Place place, GuardRuleEngine engine, VisitorTypes types, AnyHost anyHost) {
		this.place = place;
		this.engine = engine;
		this.types = types;
		this.anyHost = anyHost;
		this.standIns = (Place.NOWHERE == place) ? new StandInFiles() : null;
	}

	/** As the running node would load it, against the types its {@code bots.conf} declares now. */
	static RulesCheck onNode(GuardRuleEngine engine, String content) {
		return new GuardRulesCheck(Place.NODE, engine, VisitorTypes.active(), null).run(content);
	}

	/** As a node with this JVM's home would load it. */
	public static RulesCheck withHome(String content) {
		return new GuardRulesCheck(Place.HOME, GuardRuleEngine.forCheck(null), VisitorTypes.active(), null).run(content);
	}

	/**
	 * The lines themselves, where nothing of a node is known. The caller has set placeholders for its secrets.
	 *
	 * @param types what the node's {@code bots.conf} declares; null - not known, and a type a rule names is taken as declared
	 */
	public static RulesCheck withoutHome(String content, VisitorTypes types) {
		AnyHost anyHost = new AnyHost();
		return new GuardRulesCheck(Place.NOWHERE, GuardRuleEngine.forCheck(anyHost), types, anyHost).run(content);
	}

	private RulesCheck run(String content) {
		String text = (null == content) ? "" : content;
		String[] lines = text.split("\n", -1);
		GuardRuleParser parser = new GuardRuleParser(engine.getRedirectHosts(), (null != types) ? types : assumed(lines));
		Map<GuardRule, String> stalled = new IdentityHashMap<>();

		for (int i = 0; i < lines.length; i++) {
			String line = lines[i].trim();
			if (!line.isEmpty() && !line.startsWith("#"))
				read(i + 1, line, parser, stalled);
		}

		if (null != anyHost)
			hostsNamed = List.copyOf(anyHost.asked); // before the probes, which ask about hosts they made up
		List<GuardRule> candidate = new ArrayList<>(engine.buildInRules());
		candidate.addAll(rules.keySet());
		List<String> warnings = new ArrayList<>(engine.loadWarnings(candidate, stalled, Place.NOWHERE != place));
		if (GuardProbe.MAX_STALLED <= stalled.size())
			notChecked.add("the rules below the first " + GuardProbe.MAX_STALLED + " whose condition did not finish: whether they"
					+ " redirect to themselves, or refuse a management path");
		stalled.forEach((rule, why) -> refuse(rules.remove(rule).number(), why));

		warnings.addAll(files.warnings());
		warnings.addAll(ofTheNode(text));
		errors.sort(Comparator.comparingInt(Map.Entry::getKey));
		return new RulesCheck(errors.stream().map(error -> "line " + error.getKey() + ": " + error.getValue()).toList(),
				List.copyOf(warnings), List.copyOf(notChecked), List.copyOf(rules.values()));
	}

	private void refuse(int line, String why) {
		errors.add(Map.entry(line, why));
	}

	private void read(int number, String line, GuardRuleParser parser, Map<GuardRule, String> stalled) {
		GuardRule rule = null;
		try {
			rule = files.reading(() -> parser.parse((null == standIns) ? line : standIns.replaced(line)));
			if (GuardProbe.MAX_STALLED > stalled.size())
				GuardRuleEngine.checkNoSelfRedirect(rule);
		} catch (GuardProbeException e) {
			stalled.put(rule, e.getMessage());
		} catch (GuardConfigException e) {
			refuse(number, restored(e.getMessage()));
			return;
		}

		List<String> refusals = new ArrayList<>();
		if (Place.NODE == place)
			refusals.addAll(GuardRuleEngine.pluginPredicateRefusals(rule.getPredicates()));
		if (Place.NOWHERE != place) {
			// refused where an operator is looking: loaded, the rule would answer in text (GuardPage)
			rule.loadPages();
			for (GuardPage page : rule.getPages())
				if (null != page.getProblem())
					refusals.add("page " + page.getProblem());
		}
		if (!refusals.isEmpty()) {
			refusals.forEach(refusal -> refuse(number, refusal));
			// one refusal is enough to fix first
			stalled.remove(rule);
			return;
		}
		rules.put(rule, new Line(number, rule.getName(), line, restored(rule.toString()), rule));
		dependsOnTheNode(rule, "line " + number + ": ");
	}

	private String restored(String message) {
		return (null == standIns) ? message : standIns.restored(message);
	}

	/** What a line that parsed asks of a node and was not asked here. */
	private void dependsOnTheNode(GuardRule rule, String where) {
		boolean nowhere = Place.NOWHERE == place;
		for (GuardPredicate predicate : rule.getPredicates()) {
			String written = predicate.describe().replaceFirst("^!\\s*", "");
			if (null != predicate.pluginPredicate()) {
				if (Place.NODE != place)
					notChecked.add(where + "whether a plugin on the node answers " + written);
				else if (!PluginPredicates.isRunning())
					notChecked.add(where + written + " - no plugin has started yet");
			} else if (nowhere && written.startsWith("cookie-hmac:"))
				notChecked.add(where + "the node refuses it without " + EvidenceCookies.SECRET_PROPERTY);
			else if (nowhere && written.startsWith("edge-token"))
				notChecked.add(where + "the node refuses it without " + EdgeToken.EDGE_TOKEN_PROPERTY);
			else if (nowhere && written.startsWith("header:"))
				notChecked.add(where + "the node refuses it if it is the header of " + TlsFingerprint.HEADER_PROPERTY);
		}
		if (GuardAction.Type.CHALLENGE == rule.getAction().getType()) {
			String provider = rule.getAction().getProvider();
			if (Place.NODE != place)
				notChecked.add(where + "whether a plugin on the node runs the challenge " + provider);
			else if (!PluginEndpoints.isRunning())
				notChecked.add(where + "challenge " + provider + " - no plugin has started yet");
		}
		if (nowhere)
			for (GuardPage page : rule.getPages())
				notChecked.add("conf/" + page.getName() + ": whether the node has it");
	}

	/** What the whole file asks of a node: the part answered, as warnings; the rest goes to {@link #notChecked}. */
	private List<String> ofTheNode(String text) {
		if (Place.NOWHERE == place) {
			for (String file : standIns.named())
				notChecked.add("conf/" + file + ": whether the node has it, and what it holds");
			for (String host : hostsNamed)
				notChecked.add("redirects to " + host + ": the node refuses a host that is neither its own nor in"
						+ " front-cache.guard-rules.allowed-redirect-hosts");
			if (rules.keySet().stream().anyMatch(GuardLoadWarnings::isPerClient))
				notChecked.add("the limits per client: behind a proxy the node counts everyone as one, unless "
						+ ClientIpResolver.TRUSTED_PROXIES_PROPERTY + " names it");
			return List.of();
		}

		for (String list : files.lists())
			notChecked.add("conf/" + list + ": read as it is now - whatever writes it may write it again");
		// with a home too: the one file, against the bots.conf that is there
		for (String type : declaredTypesNamed(text))
			notChecked.add("client-type:" + type + ": declared by the bots.conf "
					+ (Place.NODE == place ? "in force now" : "of this home") + ", and a later one may not");
		if (!Boolean.parseBoolean(FCConfig.getProperty("front-cache.guard-rules.enabled", "true")))
			notChecked.add("front-cache.guard-rules.enabled=false: the node loads none of these rules");

		List<String> warnings = new ArrayList<>();
		if (Place.NODE == place && PluginEndpoints.isRunning())
			for (GuardRule rule : rules.keySet())
				if (GuardAction.Type.CHALLENGE == rule.getAction().getType()
						&& null == PluginEndpoints.challenge(rule.getAction().getProvider()))
					warnings.add(GuardRuleEngine.unavailable(rule));
		String overBudget = overBudget();
		if (null != overBudget)
			warnings.add(overBudget);
		return warnings;
	}

	private String overBudget() {
		Set<String> rates = new HashSet<>();
		Set<String> paces = new HashSet<>();
		for (GuardRule rule : rules.keySet()) {
			for (GuardPredicate predicate : rule.getPredicates())
				if (predicate instanceof RateLimitPredicate rate)
					rates.add(rate.getBucket());
			if (GuardAction.Type.PACE == rule.getAction().getType())
				paces.add(rule.getAction().getPace().getBucket());
		}
		return GuardRateLimiterRegistry.overBudget(rates.size(), paces.size());
	}

	private Set<String> declaredTypesNamed(String text) {
		Set<String> named = typesNamed(text.split("\n"));
		named.removeIf(name -> !types.declared().containsKey(name));
		return named;
	}

	/** The visitor types that are no roots and that the rules of a file name, by what is written. */
	public static Set<String> typesNamed(String... lines) {
		Set<String> named = new LinkedHashSet<>();
		for (String line : lines) {
			if (line.trim().startsWith("#"))
				continue;
			for (Matcher type = CLIENT_TYPE.matcher(line); type.find();) {
				String name = type.group(1).toLowerCase(Locale.ROOT);
				if (!VisitorTypes.isRoot(name))
					named.add(name);
			}
		}
		return named;
	}

	/** With no edge asked, every type a rule names is taken as declared: refusing it would be a guess. */
	private VisitorTypes assumed(String[] lines) {
		VisitorTypes.Builder builder = VisitorTypes.builder();
		for (String name : typesNamed(lines))
			try {
				builder.add(VisitorTypes.DIRECTIVE + " " + name + " like guest");
				notChecked.add("client-type:" + name + ": the edge's bots.conf must declare it");
			} catch (GuardConfigException e) {
				// no name a bots.conf could declare: the parser refuses the line
			}
		return builder.build();
	}

	/** Every host is one the node may redirect to, as far as is known here; the ones asked about are reported. */
	private static final class AnyHost extends AbstractSet<String> {

		private final Set<String> asked = new LinkedHashSet<>();

		@Override
		public boolean contains(Object host) {
			asked.add((String) host);
			return true;
		}

		@Override
		public Iterator<String> iterator() {
			return Collections.emptyIterator();
		}

		@Override
		public int size() {
			return 0;
		}
	}
}

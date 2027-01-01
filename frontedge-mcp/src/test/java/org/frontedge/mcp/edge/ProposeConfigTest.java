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
package org.frontedge.mcp.edge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Map;

import org.frontcache.io.ConfigFileStore;
import org.frontedge.mcp.FakeNode;
import org.junit.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/** {@code propose-config} and {@code check-config}: neither ever writes. */
public class ProposeConfigTest {

	private static final String RULES = "spam | uri~^/wp-admin | reject:403\n";

	private static final Map<String, String> FILES = Map.of("get-guard-config", file("guardConfig", RULES),
			"get-bots-config", file("botsConfig", "@type customer like guest\n"));

	@Test
	public void whatWouldChangeComesFirstWithTheHashOfWhatIsThere() throws IOException {
		try (FakeNode node = FakeNode.withKey("read", FILES)) {
			JsonNode row = propose(node, "guard-rules", RULES + "vip | client-type:customer | reject:403\n");
			JsonNode answer = row.get("answer");
			assertEquals("enforcing", answer.fieldNames().next());
			assertEquals("vip", answer.at("/enforcing/0/rule").asText());
			assertTrue(answer.get("ok").asBoolean());
			assertTrue(answer.get("diff").asText().contains("\n+vip | client-type"));
			assertEquals(ConfigFileStore.hash(RULES), row.get("baseHash").asText());
			assertTrue(node.requests().stream().allMatch(request -> request.get("action").startsWith("get-")
					|| "validate-config".equals(request.get("action"))));

			answer = propose(node, "guard-rules", RULES + "vip | client-type:custommer | allow\n").get("answer");
			assertFalse("the edge declares no such type", answer.get("ok").asBoolean());
			assertEquals(1, answer.get("errors").size());

			answer = propose(node, "guard-rules", RULES.replace("\n", "\r\n")).get("answer");
			assertTrue("the node writes \\n whatever it is sent", answer.get("unchanged").asBoolean());
		}
	}

	@Test
	public void aNodeWithoutTheFileGetsANewOne() throws IOException {
		try (FakeNode node = FakeNode.withKey("read", Map.of("get-guard-config",
				"{\"responseStatus\":\"ERROR\",\"errorDescription\":\"guard-rules.conf not found\"}"))) {
			JsonNode row = propose(node, "guard-rules", RULES);
			assertTrue(row.at("/answer/newFile").asBoolean());
			assertEquals(ConfigFileStore.hash(""), row.get("baseHash").asText());
		}
	}

	@Test
	public void aFileThatCouldNotBeReadIsNoEmptyOne() throws IOException {
		try (FakeNode node = FakeNode.withKey("read", Map.of("get-guard-config",
				"{\"responseStatus\":\"ERROR\",\"errorDescription\":\"disk failure\"}"))) {
			JsonNode row = propose(node, "guard-rules", RULES);
			assertEquals("refused", row.get("outcome").asText());
			assertFalse(row.has("answer"));
		}
	}

	@Test
	public void aPluginsFileIsNotCompared() throws IOException {
		try (FakeNode node = FakeNode.withKey("read", FILES)) {
			assertEquals("not-allowed", propose(node, "plugin:alerts", "alerts { }").get("outcome").asText());
			assertThrows(IllegalArgumentException.class, () -> propose(node, "frontcache.properties", "a=b"));
			assertEquals(0, node.everyRequest().size());
		}
	}

	@Test
	public void aCheckAsksNoNodeUnlessOneIsNamed() throws IOException {
		try (FakeNode node = FakeNode.withKey("read", FILES)) {
			Tools tools = Ask.tools(Ask.edge("e", node), Ask.dead("down"));
			Map<String, Object> rule = Map.of("file", "guard-rules", "content", "vip | client-type:custommer | allow");
			JsonNode alone = Ask.call(tools, "check-config", rule);
			assertTrue(alone.get("ok").asBoolean());
			assertTrue(alone.get("notChecked").toString().contains("client-type:custommer"));
			assertEquals(0, node.everyRequest().size());

			JsonNode against = Ask.call(tools, "check-config", with(rule, "edge", "e"));
			assertFalse(against.get("ok").asBoolean());
			assertEquals("2.17.0", against.get("edgeRelease").asText());

			JsonNode silent = Ask.call(tools, "check-config", with(rule, "edge", "down"));
			assertTrue(silent.get("notChecked").toString().contains("edge down, which gave no answer"));
		}
	}

	private static final String CHECKED = "{\"action\":\"validate-config\",\"responseStatus\":\"OK\",\"valid\":false,"
			+ "\"validationErrors\":[\"line 1: of the node\"],\"warnings\":[\"a score nobody reads\"],\"notChecked\":[],"
			+ "\"release\":\"2.18.0\",\"rules\":0,\"writeRefusal\":\"writes are off\"}";

	private static Map<String, String> answering(String validate) {
		Map<String, String> answers = new java.util.HashMap<>(FILES);
		answers.put("validate-config", validate);
		return answers;
	}

	/** What the node says of the file is what is passed on, and not what this server would have said. */
	@Test
	public void anEdgeThatChecksIsTheOneThatIsAsked() throws IOException {
		try (FakeNode node = FakeNode.withKey("read", answering(CHECKED))) {
			Tools tools = Ask.tools(Ask.edge("e", node));
			JsonNode check = Ask.call(tools, "check-config", Map.of("file", "guard-rules", "content", RULES, "edge", "e"));
			assertEquals("node", check.get("checkedBy").asText());
			assertFalse(check.get("ok").asBoolean());
			assertEquals("[\"line 1: of the node\"]", check.get("errors").toString());
			assertEquals("[\"a score nobody reads\"]", check.get("warnings").toString());
			assertEquals("writes are off", check.get("writeRefusal").asText());
			assertEquals("2.18.0", check.get("parserRelease").asText());

			JsonNode answer = propose(node, "guard-rules", RULES).get("answer");
			assertEquals("node", answer.get("checkedBy").asText());
			assertFalse(answer.get("ok").asBoolean());
		}
	}

	/** A node that did not check says nothing about the file: neither its errors nor "valid". */
	@Test
	public void aNodeThatDidNotCheckIsNoVerdict() throws IOException {
		for (String none : new String[] { "{\"action\":\"ping\",\"responseStatus\":\"OK\"}",
				"{\"action\":\"validate-config\",\"responseStatus\":\"ERROR\",\"errorDescription\":\"a check is already running\"}" })
			try (FakeNode node = FakeNode.withKey("read", answering(none))) {
				JsonNode check = Ask.call(Ask.tools(Ask.edge("e", node)), "check-config",
						Map.of("file", "guard-rules", "content", RULES, "edge", "e"));
				assertEquals("server", check.get("checkedBy").asText());
				assertTrue(check.get("ok").asBoolean());
				assertEquals(none.contains("ERROR"), check.get("notChecked").toString().contains("a check is already running"));
			}
	}

	/** The node is sent its own line where the agent was shown a masked one, and what it quotes of it is masked again. */
	@Test
	public void aMaskedLineIsCheckedWholeAndQuotedMasked() throws IOException {
		String rule = "key | header:X-Auth-Token~s3cret | allow";
		Map<String, String> answers = answering("{\"action\":\"validate-config\",\"responseStatus\":\"OK\",\"valid\":false,"
				+ "\"validationErrors\":[\"line 1: no: " + rule + "\"],\"warnings\":[],\"notChecked\":[]}");
		answers.put("get-guard-config", file("guardConfig", rule + "\n"));
		try (FakeNode node = FakeNode.withKey("read", answers)) {
			JsonNode check = Ask.call(Ask.tools(Ask.edge("e", node)), "check-config", Map.of("file", "guard-rules", "content",
					rule.replace("s3cret", "<fc-redacted>") + "\n", "edge", "e"));
			assertEquals("node", check.get("checkedBy").asText());
			assertFalse(check.toString(), check.toString().contains("s3cret"));
			assertTrue(node.requests().stream().anyMatch(request -> "validate-config".equals(request.get("action"))
					&& request.get("content").contains("s3cret")));
		}
	}

	private static Map<String, Object> with(Map<String, Object> arguments, String name, Object value) {
		Map<String, Object> all = new java.util.HashMap<>(arguments);
		all.put(name, value);
		return all;
	}

	private static JsonNode propose(FakeNode node, String file, String content) {
		return Ask.row(node, "propose-config", Map.of("edge", "e", "file", file, "content", content));
	}

	private static String file(String field, String content) {
		return JsonNodeFactory.instance.objectNode().put("responseStatus", "OK").put(field, content).toString();
	}
}

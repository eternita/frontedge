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
package org.frontcache.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.frontcache.io.ActionResponse;
import org.frontcache.io.ConfigFile;
import org.frontcache.io.ValidateConfigActionResponse;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The three answers of {@code validate-config}'s client: the node's, "it cannot", and none. */
public class ValidateConfigFallbackTest {

	private StubNode node;

	@Before
	public void startStub() throws java.io.IOException {
		node = new StubNode();
		node.start();
	}

	@After
	public void stopStub() {
		node.stop();
	}

	private ValidateConfigActionResponse check() {
		return new FrontCacheClient(node.url(), "test-api-key").validateConfig(ConfigFile.GUARD_RULES, "x | uri~^/ | allow\n");
	}

	@Test
	public void aCurrentNodesAnswerIsPassedThrough() {
		node.answerWith("{\"action\":\"validate-config\",\"responseStatus\":\"OK\",\"file\":\"guard-rules.conf\",\"valid\":true,"
				+ "\"warnings\":[\"w\"],\"notChecked\":[\"n\"],\"rules\":1,\"release\":\"2.18.0\",\"of a later node\":1}");
		ValidateConfigActionResponse answer = check();
		assertTrue(answer.isValid());
		assertEquals(List.of("w"), answer.getWarnings());
		assertEquals(List.of("n"), answer.getNotChecked());
		assertEquals(Integer.valueOf(1), answer.getRules());
		assertEquals(List.of("validate-config"), node.actionsSeen());
	}

	/** A ping parses into any answer as an OK: read as it is, every file would be valid on every older node. */
	@Test
	public void aPingIsNoVerdict() {
		node.answerWith("{\"action\":\"ping\",\"responseStatus\":\"OK\"}");
		ValidateConfigActionResponse answer = check();
		assertEquals(ActionResponse.RESPONSE_STATUS_ERROR, answer.getResponseStatus());
		assertFalse(answer.isValid());
		assertTrue(answer.getErrorDescription(), answer.getErrorDescription().contains("predates validate-config"));
	}

	@Test
	public void noJsonIsNoAnswer() {
		node.answerWith("<html>502</html>");
		assertNull(check());
	}
}

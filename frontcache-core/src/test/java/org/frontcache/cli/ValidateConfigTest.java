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
package org.frontcache.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.frontcache.core.TlsFingerprint;
import org.frontcache.guard.lab.LabTestHome;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** {@code bin/frontcache validate-config}: what it prints, and the exit status a deployment goes by. */
public class ValidateConfigTest {

	@Rule
	public LabTestHome home = new LabTestHome();

	private final ByteArrayOutputStream out = new ByteArrayOutputStream();
	private final ByteArrayOutputStream err = new ByteArrayOutputStream();
	private String input = "";

	@Before
	public void rememberWhatACheckWithoutAHomeSets() {
		home.set(TlsFingerprint.HEADER_PROPERTY, "");
	}

	private int run(String... arguments) {
		out.reset();
		err.reset();
		return ValidateConfig.run(List.of(arguments), new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
				new PrintStream(out), new PrintStream(err));
	}

	@Test
	public void theExitStatusIsTheVerdict() throws Exception {
		String good = home.conf("../new.conf", "office | client-ip:@office.txt | allow\n").getPath();
		String bad = home.conf("../bad.conf", "ok | uri~^/a | allow\nx | uri- | allow\n").getPath();
		assertEquals(0, run("--file", "guard-rules", good));
		assertTrue(out.toString(), out.toString().startsWith("guard-rules.conf: valid, 1 rule"));
		assertEquals(1, run("--file", "guard-rules", bad));
		assertTrue(out.toString(), out.toString().contains("REFUSED") && out.toString().contains("line 2: "));
		assertEquals("", err.toString());
	}

	@Test
	public void standardInputAndAHome() {
		input = "Googlebot\r\nbad | ua~( | bot\r\n";
		assertEquals(1, run("--home", home.home.getPath(), "--file", "bots", "-"));
		input = "Googlebot\r\n";
		assertEquals(0, run("--home", home.home.getPath(), "--file", "bots", "-"));
	}

	/** The one check of files against each other: a type declared in the tree's bots.conf and used in its guard rules. */
	@Test
	public void aWholeHomeIsCheckedTogether() throws Exception {
		home.conf("guard-rules.conf", "vip | client-type:customer | allow\n");
		home.conf("dynamic-urls.conf", "^/cart\n");
		assertEquals(0, run("--home", home.home.getPath(), "--json"));
		JsonNode report = new ObjectMapper().readTree(out.toString());
		assertEquals(1, report.path("version").asInt());
		assertTrue(report.path("valid").asBoolean());
		assertEquals(List.of("guard-rules.conf", "bots.conf", "dynamic-urls.conf"), report.path("files").findValuesAsText("file"));
		assertTrue(report.path("files").get(2).path("rules").isMissingNode());

		home.conf("guard-rules.conf", "vip | client-type:custommer | allow\n");
		assertEquals(1, run("--home", home.home.getPath()));
		assertEquals("only the files asked for", 0, run("--home", home.home.getPath(), "--file", "bots,dynamic-urls"));
	}

	@Test
	public void withoutAHomeItSaysWhatItDoesNotKnow() {
		input = "vip | client-type:nobody ; client-ip:@none.txt | allow\n";
		assertEquals(1, run("--file", "guard-rules", "-"));
		assertEquals(0, run("--no-home", "--file", "guard-rules", "-"));
		assertTrue(out.toString(), out.toString().contains("not checked:") && out.toString().contains("conf/none.txt"));
	}

	/** Never 0 and never 1: a pipeline that could not check must not install, nor blame the file. */
	@Test
	public void noCheckIsNeitherVerdict() {
		for (String[] arguments : new String[][] { { "--file", "plugin:alerts", "-" }, { "--file", "nonsense", "-" }, { "-" },
				{ "--file", "bots", "/no/such/file" }, { "--home", "/no/such/home" }, { "--what" }, { "--file" }, { "--no-home" },
				{ "--file", "bots,guard-rules", "-" }, { "--file", "fallbacks" }, { "--file", "bots", "-", "-" },
				{ "--home", "/a", "--home", "/b" }, { "--home", "/a", "--no-home", "--file", "bots", "-" } }) {
			assertEquals(List.of(arguments).toString(), 2, run(arguments));
			assertTrue(List.of(arguments).toString(), err.toString().startsWith("validate-config: "));
			assertEquals("", out.toString());
		}
	}

	@Test
	public void aMaskedViewIsNoFile() {
		input = "# <fc-redacted>\nGooglebot\n";
		assertEquals(1, run("--file", "bots", "-"));
	}

	@Test
	public void helpIsNoCheckAndNoFailure() {
		assertEquals(0, run("--help"));
		assertTrue(out.toString().startsWith("validate-config "));
	}
}

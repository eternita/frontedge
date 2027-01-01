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
/*
 * The Check button: what a node said of the text in the editor is shown as what it is. A node that did not check is no
 * verdict, and an answer about a text that has changed since is not shown beside the new one.
 */
const test = require("node:test");
const assert = require("node:assert");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const SCRIPT = path.join(__dirname, "..", "..", "main", "webapp", "WEB-INF", "static", "js", "fc-config-editor.js");

class Element {
	constructor(tag) { this.tag = tag; this.className = ""; this.children = []; this.text = ""; }
	set textContent(text) { this.children = []; this.text = text; }
	get textContent() { return this.text + this.children.map((child) => child.textContent).join("\n"); }
	appendChild(child) { this.children.push(child); return child; }
}

function load(fetch) {
	const context = { fetch, URLSearchParams, document: { createElement: (tag) => new Element(tag) } };
	vm.createContext(context);
	vm.runInContext(fs.readFileSync(SCRIPT, "utf8") + "\nthis.FcConfigEditor = FcConfigEditor;", context);
	return context.FcConfigEditor;
}

function editor(content) {
	const results = new Element("div");
	const panel = { querySelector: () => results };
	const fields = { "input[name=file]": "guard-rules", "input[name=edge]": "http://n1/", ".fc-config-textarea": content };
	return { results, panel, form: { closest: () => panel, querySelector: (selector) => ({ value: fields[selector] }) } };
}

const answers = (rows, status) => () => Promise.resolve({ ok: !status, status: status || 200, json: () => Promise.resolve(rows) });
const valid = { edge: "http://n1/", refusal: null, valid: true, errors: [], warnings: [], notChecked: [], writeRefusal: null };

test("a node that did not check is neither valid nor an error in the file", () => {
	const shown = load()._verdict({ ...valid, valid: false, refusal: "cannot check: this node predates validate-config" });
	assert.strictEqual(shown.alert, "alert-warning");
	assert.strictEqual(shown.text, "not checked - cannot check: this node predates validate-config");
	assert.strictEqual(shown.lists.length, 0);
});

test("the three lists are told apart, and an empty one is not shown", () => {
	const verdict = load()._verdict;
	assert.strictEqual(verdict(valid).alert, "alert-success");
	assert.strictEqual(verdict({ ...valid, warnings: ["w"] }).alert, "alert-warning");
	const refused = verdict({ ...valid, valid: false, errors: ["line 1: no"], notChecked: ["a list"], writeRefusal: "writes are off" });
	assert.strictEqual(refused.alert, "alert-danger");
	assert.deepStrictEqual(Array.from(refused.lists, (list) => list.title), ["refused", "not checked", "a save would be refused"]);
});

test("the text in the editor is what is sent, and every node's answer is shown", async () => {
	let sent;
	const page = editor("a | uri~^/a | allow\n");
	await load((url, options) => { sent = { url, options }; return answers([valid, { ...valid, edge: "http://n2/", valid: false, errors: ["line 1: <b>"] }])(); })
		._check(page.form, "all");
	assert.strictEqual(sent.url, "check-config");
	assert.strictEqual(sent.options.method, "POST");
	assert.strictEqual(sent.options.body.get("content"), "a | uri~^/a | allow\n");
	assert.strictEqual(sent.options.body.get("scope"), "all");
	assert.strictEqual(page.results.children.length, 2);
	assert.match(page.results.textContent, /http:\/\/n2\/[^]*line 1: <b>/);
});

test("an answer about a text that changed meanwhile is dropped", async () => {
	const page = editor("x");
	let answer;
	const script = load(() => new Promise((resolve) => { answer = resolve; }));
	const checking = script._check(page.form, "node");
	script._clearChecks(page.panel);
	answer(await answers([valid])());
	await checking;
	assert.strictEqual(page.results.textContent, "");
});

test("no answer of the console's is a verdict", async () => {
	for (const fetch of [answers([], 401), answers([], 403), answers([]), () => Promise.reject(new Error("gone"))]) {
		const page = editor("x");
		await load(fetch)._check(page.form, "node");
		assert.match(page.results.textContent, /^not checked - |\nnot checked - |not checked - /);
		assert.doesNotMatch(page.results.textContent, /valid|checking/);
	}
});

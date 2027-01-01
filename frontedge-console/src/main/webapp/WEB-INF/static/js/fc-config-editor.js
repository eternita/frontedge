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
 * The Edit / Save / Save to all nodes / Check / Cancel behaviour of the Configs screens.
 *
 * Dependency-free, like fc-dashboard.js and fc-edges-status.js. jQuery is on the page (Bootstrap 3
 * needs it) but nothing here does, and a control that switches a page between read-only and editable
 * is not the place to acquire a dependency.
 */
var FcConfigEditor = (function () {
	"use strict";

	var editing = false;
	var fileName = "";

	function activePanel() {
		return document.querySelector(".tab-content .tab-pane.active");
	}

	function panels() {
		return Array.prototype.slice.call(document.querySelectorAll(".tab-content .tab-pane"));
	}

	function textareaOf(panel) {
		return panel ? panel.querySelector(".fc-config-textarea") : null;
	}

	function buttonsOf(panel) {
		return panel ? panel.querySelector(".fc-config-buttons") : null;
	}

	/*
	 * The pristine text, captured at load rather than when Edit is clicked.
	 *
	 * It has to be the load-time value: Cancel restores it, and a second Edit after a Cancel must go
	 * back to what the node sent, not to whatever was on screen when Edit was last pressed.
	 */
	function stashPristine() {
		panels().forEach(function (panel) {
			var textarea = textareaOf(panel);
			if (textarea && null === textarea.getAttribute("data-pristine")) {
				textarea.setAttribute("data-pristine", textarea.value);
			}
		});
	}

	function isDirty() {
		return panels().some(function (panel) {
			var textarea = textareaOf(panel);
			return textarea && textarea.value !== textarea.getAttribute("data-pristine");
		});
	}

	function setEditing(on) {
		editing = on;

		var editButton = document.getElementById("fc-config-edit");
		if (editButton) {
			editButton.style.display = on ? "none" : "";
		}

		panels().forEach(function (panel) {
			var textarea = textareaOf(panel);
			var buttons = buttonsOf(panel);

			// a view without the file's secrets is not the file: it is never unlocked, and the node refuses it
			if (textarea && !textarea.hasAttribute("data-fc-masked")) {
				// Every tab becomes editable, not only the active one: the panels all live in the DOM,
				// so switching tabs mid-edit must not silently drop what was typed in the one left
				// behind. Each panel's own form posts only its own textarea, to its own edge.
				if (on) {
					textarea.removeAttribute("readonly");
					textarea.classList.add("fc-config-editable");
				} else {
					textarea.setAttribute("readonly", "readonly");
					textarea.classList.remove("fc-config-editable");
				}
			}
			if (buttons) {
				buttons.style.display = on ? "" : "none";
			}
		});

		if (on) {
			var textarea = textareaOf(activePanel());
			if (textarea && !textarea.hasAttribute("data-fc-masked")) {
				textarea.focus();
			}
		}
	}

	function cancel() {
		panels().forEach(function (panel) {
			var textarea = textareaOf(panel);
			if (textarea) {
				textarea.value = textarea.getAttribute("data-pristine");
			}
			clearChecks(panel);
		});
		setEditing(false);
	}

	/*
	 * SHA-256 of the text the node gave us, so the node can refuse a save that would clobber someone
	 * else's edit.
	 *
	 * crypto.subtle is undefined on a page that is neither https nor localhost - a plain-http console
	 * on a named host, which is a common deployment. In that case the hash is left empty and the node
	 * skips the check, saying so in its response. That is the right trade: computing it server-side
	 * from a posted "original" field would be comparing the node's disk against text the browser sent,
	 * so a stale tab would still win, and refusing to save at all would break those consoles outright.
	 */
	function baseHashFor(textarea) {
		var pristine = textarea.getAttribute("data-pristine");

		if (!window.crypto || !window.crypto.subtle || !window.TextEncoder) {
			return Promise.resolve("");
		}

		// The node normalizes CRLF to LF before hashing, so hash the same shape here - a textarea
		// rendered from the server holds LF, but a value that has been through a form round trip may
		// not, and a mismatch here would read as a phantom conflict.
		var normalized = pristine.replace(/\r\n/g, "\n").replace(/\r/g, "\n");

		return window.crypto.subtle.digest("SHA-256", new TextEncoder().encode(normalized))
			.then(function (buffer) {
				return Array.prototype.map.call(new Uint8Array(buffer), function (b) {
					return ("0" + b.toString(16)).slice(-2);
				}).join("");
			})
			.catch(function () {
				return "";
			});
	}

	function submit(form, scope) {
		var textarea = form.querySelector(".fc-config-textarea");
		var panel = form.closest(".tab-pane");
		var edgeName = panel ? panel.getAttribute("data-edge-name") : "";

		if ("all" === scope) {
			var count = panels().filter(function (p) {
				return null !== textareaOf(p);
			}).length;

			// Config files legitimately differ between nodes - this project's own e2e fleet keeps the
			// filter node on pre-2.9.0 resilience keys and a bare-keyword bots.conf on purpose - so
			// flattening them all is a thing to be asked about, not a second Save button.
			if (!window.confirm("Overwrite conf/" + fileName + " on ALL " + count
					+ " nodes with this content?\n\nNodes whose file differs today will lose that difference.")) {
				return;
			}
		}

		form.querySelector("input[name=scope]").value = scope;

		baseHashFor(textarea).then(function (hash) {
			form.querySelector("input[name=baseHash]").value = hash;
			// Past the confirm and the hash: from here the page is leaving, so the unsaved-changes
			// guard must not fire.
			editing = false;
			form.submit();
		});
	}

	/* ---- Check: what the nodes say of the text, which stays in the editor ---- */

	/*
	 * One row of an answer as it is shown. A row with a refusal is no verdict: it is said as one, never as an error in the
	 * file and never as "valid".
	 */
	function verdict(row) {
		if (row.refusal) {
			return { alert: "alert-warning", text: "not checked - " + row.refusal, lists: [] };
		}
		var lists = [
			{ title: "refused", messages: row.errors, code: true },
			{ title: "loading it, the node would log", messages: row.warnings },
			{ title: "not checked", messages: row.notChecked }
		].filter(function (list) {
			return list.messages && 0 < list.messages.length;
		});
		if (row.writeRefusal) {
			lists.push({ title: "a save would be refused", messages: [row.writeRefusal] });
		}
		return {
			alert: !row.valid ? "alert-danger" : row.warnings && 0 < row.warnings.length ? "alert-warning" : "alert-success",
			text: (row.valid ? "valid" : "the node would refuse this file") + " - nothing was written",
			lists: lists
		};
	}

	function element(tag, className, text) {
		var created = document.createElement(tag);
		if (className) {
			created.className = className;
		}
		if (text) {
			// never innerHTML: a message quotes the file
			created.textContent = text;
		}
		return created;
	}

	function show(results, rows) {
		results.textContent = "";
		rows.forEach(function (row) {
			var shown = verdict(row);
			var box = element("div", "alert " + shown.alert);
			box.appendChild(element("strong", "", row.edge));
			box.appendChild(element("span", "", " \u2014 " + shown.text));
			shown.lists.forEach(function (list) {
				box.appendChild(element("div", "fc-config-check-title", list.title + ":"));
				var items = box.appendChild(element("ul", ""));
				list.messages.forEach(function (message) {
					items.appendChild(element("li", "")).appendChild(element(list.code ? "code" : "small", "", message));
				});
			});
			results.appendChild(box);
		});
	}

	function clearChecks(panel) {
		var results = panel ? panel.querySelector(".fc-config-checks") : null;
		if (results) {
			results.textContent = "";
			// an answer still under way is about a text that is gone
			results.fcCheck = (results.fcCheck || 0) + 1;
		}
	}

	function check(form, scope) {
		var panel = form.closest(".tab-pane");
		var results = panel.querySelector(".fc-config-checks");
		clearChecks(panel);
		var asked = results.fcCheck;
		var body = new URLSearchParams();
		body.set("file", form.querySelector("input[name=file]").value);
		body.set("edge", form.querySelector("input[name=edge]").value);
		body.set("scope", scope);
		body.set("content", form.querySelector(".fc-config-textarea").value);
		results.appendChild(element("div", "text-muted", "checking\u2026"));

		function failed(why) {
			if (asked === results.fcCheck) {
				results.textContent = "";
				results.appendChild(element("div", "alert alert-warning", "not checked - " + why));
			}
		}

		return fetch("check-config", { method: "POST", credentials: "same-origin", headers: { "Accept": "application/json" }, body: body })
			.then(function (response) {
				if (401 === response.status) {
					// not a redirect: the text being edited would be gone
					return failed("you are signed out; sign in from another tab, then check again");
				}
				if (!response.ok) {
					return failed("the console answered " + response.status);
				}
				return response.json().then(function (rows) {
					if (asked !== results.fcCheck) {
						return;
					}
					if (0 === rows.length) {
						return failed("no node has this file");
					}
					show(results, rows);
				});
			})
			.catch(function () {
				failed("the console did not answer");
			});
	}

	function attach(editButton, configFileName) {
		fileName = configFileName || "";
		stashPristine();

		if (editButton) {
			editButton.addEventListener("click", function () {
				setEditing(true);
			});
		}

		document.addEventListener("click", function (event) {
			var target = event.target.closest ? event.target.closest("button") : null;
			if (!target) {
				return;
			}

			if (target.classList.contains("fc-config-cancel")) {
				event.preventDefault();
				cancel();
				return;
			}

			var form = target.closest(".fc-config-form");
			if (!form) {
				return;
			}

			if (target.classList.contains("fc-config-save")) {
				event.preventDefault();
				submit(form, "node");
			} else if (target.classList.contains("fc-config-save-all")) {
				event.preventDefault();
				submit(form, "all");
			} else if (target.classList.contains("fc-config-check")) {
				event.preventDefault();
				check(form, "node");
			} else if (target.classList.contains("fc-config-check-all")) {
				event.preventDefault();
				check(form, "all");
			}
		});

		// a verdict beside another text than the one it is about reads as one about this text
		document.addEventListener("input", function (event) {
			if (event.target.classList && event.target.classList.contains("fc-config-textarea")) {
				clearChecks(event.target.closest(".tab-pane"));
			}
		});

		window.addEventListener("beforeunload", function (event) {
			if (editing && isDirty()) {
				// Switching tabs keeps edits (the panels are all in the DOM); navigating away does not.
				event.preventDefault();
				event.returnValue = "";
				return "";
			}
		});
	}

	return { attach: attach, _verdict: verdict, _check: check, _clearChecks: clearChecks };
})();

"use strict";

const POLL_MS = 2000;
const MAX_TOOLTIP_MISSING = 24;

const view = {
	data: null,
	etag: null,
	clockOffset: 0,
	focus: localStorage.getItem("rivals.focus") || "both",
	tab: localStorage.getItem("rivals.tab") || "all",
	openDetails: new Set(),
	auth: loadAuth(),
	loginChoice: null,
	pollTimer: null,
};

function loadAuth() {
	try {
		const auth = JSON.parse(localStorage.getItem("rivals.auth"));
		return auth && auth.viewer ? auth : null;
	} catch (e) {
		return null;
	}
}

const $ = (id) => document.getElementById(id);

function el(tag, attrs = {}, ...children) {
	const node = document.createElement(tag);
	for (const [key, value] of Object.entries(attrs)) {
		if (value === undefined || value === null || value === false) continue;
		if (key === "class") node.className = value;
		else if (key === "style") Object.assign(node.style, value);
		else if (key.startsWith("on")) node.addEventListener(key.slice(2), value);
		else node.setAttribute(key, value);
	}
	for (const child of children.flat()) {
		if (child === null || child === undefined || child === false) continue;
		node.append(child instanceof Node ? child : document.createTextNode(String(child)));
	}
	return node;
}

// ---- data helpers ----

function teamAdv(team, id) {
	return team.advancements[id] || null;
}

function isDone(team, adv) {
	const progress = teamAdv(team, adv.id);
	return !!(progress && progress.done);
}

function countOf(team, adv) {
	const progress = teamAdv(team, adv.id);
	return progress ? progress.count : 0;
}

function hasCriterion(team, adv, criterion) {
	const progress = teamAdv(team, adv.id);
	return !!(progress && progress.got[criterion]);
}

// What the server lets this viewer see of each team (privacy settings):
// "full" (own team, organizers), "completed", "summary" or "hidden".
function showsCount(team) {
	return team.visibility !== "hidden";
}

function showsCompleted(team) {
	return team.visibility === "completed" || team.visibility === "full";
}

function showsCriteria(team) {
	return team.visibility === "full";
}

function isOwn(team) {
	return team.id === view.data.viewer;
}

function visibleTeams() {
	return view.data.teams.filter(showsCompleted);
}

function ownTeam() {
	return view.data.teams.find(isOwn);
}

function allAdvancements() {
	return view.data.categories.flatMap((c) => c.advancements);
}

function focusTeams() {
	const teams = visibleTeams();
	return view.focus === "both" ? teams : teams.filter((t) => t.id === view.focus);
}

function formatDuration(ms) {
	const total = Math.max(0, Math.floor(ms / 1000));
	const h = Math.floor(total / 3600);
	const m = Math.floor((total % 3600) / 60);
	const s = total % 60;
	return `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
}

function timeAgo(at) {
	const seconds = Math.max(0, Math.floor((Date.now() + view.clockOffset - at) / 1000));
	if (seconds < 60) return `${seconds}s ago`;
	if (seconds < 3600) return `${Math.floor(seconds / 60)}m ago`;
	return `${Math.floor(seconds / 3600)}h ago`;
}

// ---- icons ----

// Icons are rendered by the server like the in-game inventory (64px PNGs, shown at 32px).
function letterIcon(itemId, title) {
	return el("div", { class: "icon letter" }, (title || itemId.split(":").pop()).charAt(0).toUpperCase());
}

function iconNode(itemId, title) {
	if (!view.data.texturesReady) return letterIcon(itemId, title);
	const [namespace, path] = itemId.includes(":") ? itemId.split(":") : ["minecraft", itemId];
	return el("img", {
		class: "icon",
		src: `icon/${namespace}/${path}.png`,
		alt: "",
		draggable: "false",
		onerror: (e) => e.target.replaceWith(letterIcon(itemId, title)),
	});
}

// ---- tooltip ----

const tooltip = $("tooltip");

function showTooltip(event, adv) {
	const parts = [
		el("div", { class: `title ${adv.frame}` }, adv.title),
		el("div", { class: "desc" }, adv.description),
	];
	const total = adv.criteria.length;
	for (const team of visibleTeams()) {
		const progress = teamAdv(team, adv.id);
		let status;
		if (progress && progress.done) {
			status = `done by ${progress.by}, ${timeAgo(progress.at)}`;
		} else if (total > 1 && showsCriteria(team)) {
			status = `${countOf(team, adv)}/${total}`;
		} else {
			status = "not done";
		}
		parts.push(el("div", { style: { color: team.color } }, `${team.name}: ${status}`));
	}
	const own = ownTeam();
	if (total > 1 && own && !isDone(own, adv)) {
		const missing = adv.criteria.filter(([name]) => !hasCriterion(own, adv, name)).map(([, label]) => label);
		const shown = missing.slice(0, MAX_TOOLTIP_MISSING).join(", ");
		const more = missing.length > MAX_TOOLTIP_MISSING ? ` and ${missing.length - MAX_TOOLTIP_MISSING} more` : "";
		parts.push(el("div", { class: "missing" }, `${own.name} missing: ${shown}${more}`));
	}
	tooltip.replaceChildren(...parts);
	tooltip.hidden = false;
	moveTooltip(event);
}

function moveTooltip(event) {
	const pad = 14;
	const rect = tooltip.getBoundingClientRect();
	let x = event.clientX + pad;
	let y = event.clientY + pad;
	if (x + rect.width > window.innerWidth) x = event.clientX - rect.width - pad;
	if (y + rect.height > window.innerHeight) y = window.innerHeight - rect.height - 4;
	tooltip.style.left = `${Math.max(4, x)}px`;
	tooltip.style.top = `${Math.max(4, y)}px`;
}

function hideTooltip() {
	tooltip.hidden = true;
}

// ---- rendering ----

function slotNode(adv) {
	const teams = visibleTeams();
	const total = adv.criteria.length;
	const dim = !focusTeams().some((t) => isDone(t, adv));
	const marks = teams.length === 0 ? null : el("div", { class: "marks" }, teams.map((team) => {
		const fraction = isDone(team, adv) ? 1 : countOf(team, adv) / total;
		return el("div", { class: "mark" }, el("span", { style: { width: `${fraction * 100}%`, background: team.color } }));
	}));
	// Vanilla frame sprites from the client jar: gold when obtained, grey when not.
	const framed = view.data.texturesReady;
	const frameUrl = `url("tex/gui/sprites/advancements/${adv.frame}_frame_${dim ? "unobtained" : "obtained"}.png")`;
	return el("div", {
		class: `slot ${adv.frame}${dim ? " dim" : ""}${framed ? " framed" : ""}`,
		style: framed ? { backgroundImage: frameUrl } : {},
		onmouseenter: (e) => showTooltip(e, adv),
		onmousemove: moveTooltip,
		onmouseleave: hideTooltip,
	}, iconNode(adv.icon, adv.title), marks);
}

function xpBar(fraction, color, label) {
	return el("div", { class: "xpbar" },
		el("span", { style: { width: `${Math.min(1, fraction) * 100}%`, background: color } }),
		label ? el("em", {}, label) : null,
	);
}

function renderTeams() {
	const { teams, total } = view.data;
	$("teams").replaceChildren(...teams.map((team) => {
		const known = showsCount(team);
		const percent = known && total ? Math.floor((team.done / total) * 100) : 0;
		const finished = team.finished
			? el("div", { class: "finished" }, team.finishedIn != null ? `Finished in ${formatDuration(team.finishedIn)}` : "Finished!")
			: null;
		return el("div", { class: "panel team" },
			el("div", { class: "team-head" },
				el("h2", { class: "team-name", style: { color: team.color } }, team.name),
				el("div", { class: "team-count", title: known ? null : "Hidden by the server's privacy settings" }, known ? `${team.done}/${total}` : `?/${total}`),
			),
			xpBar(known && total ? team.done / total : 0, team.color, known ? `${percent}%` : "?"),
			finished,
			el("ul", { class: "members" }, team.members.map((m) =>
				el("li", { class: m.online ? "on" : "off", title: m.online ? "online" : "offline" },
					el("img", { src: `https://mc-heads.net/avatar/${encodeURIComponent(m.name)}/16`, alt: "", onerror: (e) => e.target.remove() }),
					m.name,
					el("i", { class: "dot" }),
				),
			)),
		);
	}));
}

function renderControls() {
	const teams = visibleTeams();
	const focusOptions = teams.length > 1 ? [{ id: "both", name: "All teams" }, ...teams] : [];
	$("focus").replaceChildren(...focusOptions.map((option) =>
		el("button", {
			class: `button${view.focus === option.id ? " active" : ""}`,
			style: option.color ? { color: view.focus === option.id ? option.color : undefined } : {},
			onclick: () => {
				view.focus = option.id;
				localStorage.setItem("rivals.focus", option.id);
				render();
			},
		}, option.name),
	));
	const tabs = [{ id: "all", title: "All" }, ...view.data.categories];
	$("tabs").replaceChildren(...tabs.map((tab) =>
		el("button", {
			class: `button${view.tab === tab.id ? " active" : ""}`,
			onclick: () => {
				view.tab = tab.id;
				localStorage.setItem("rivals.tab", tab.id);
				render();
			},
		}, tab.title),
	));
}

function renderCategories() {
	const categories = view.data.categories.filter((c) => view.tab === "all" || c.id === view.tab);
	$("categories").replaceChildren(...categories.map((category) => {
		const counts = visibleTeams().map((team) => {
			const done = category.advancements.filter((a) => isDone(team, a)).length;
			return el("span", { style: { color: team.color } }, `${done}/${category.advancements.length}`);
		});
		return el("div", { class: "panel" },
			el("div", { class: "category-head" },
				iconNode(category.icon, category.title),
				el("h2", {}, category.title),
				el("div", { class: "counts" }, counts),
			),
			el("div", { class: "grid" }, category.advancements.map(slotNode)),
		);
	}));
}

function renderProgressive() {
	const teams = visibleTeams();
	const detailed = teams.filter(showsCriteria);
	const progressive = allAdvancements().filter((a) => a.criteria.length > 1);
	$("progressive").replaceChildren(...progressive.map((adv) => {
		const total = adv.criteria.length;
		const details = el("details", {
			class: "prog",
			open: view.openDetails.has(adv.id) ? "" : null,
			ontoggle: (e) => (e.target.open ? view.openDetails.add(adv.id) : view.openDetails.delete(adv.id)),
		},
			el("summary", {},
				slotNode(adv),
				el("div", { class: "prog-title" }, adv.title),
				el("div", { class: "prog-bars" }, teams.map((team) => {
					const done = isDone(team, adv);
					const count = done ? total : countOf(team, adv);
					const label = showsCriteria(team) || done ? `${count}/${total}` : "?";
					return el("div", { class: "prog-bar" },
						xpBar(count / total, team.color),
						el("b", { style: { color: team.color } }, label),
					);
				})),
			),
			el("div", { class: "criteria" }, adv.criteria.map(([name, label]) => {
				const got = detailed.map((team) => isDone(team, adv) || hasCriterion(team, adv, name));
				return el("div", { class: got.length && got.every(Boolean) ? "all" : "" },
					detailed.map((team, i) => el("i", { title: team.name, style: { background: got[i] ? team.color : "transparent" } })),
					label,
				);
			})),
		);
		return details;
	}));
}

function renderRecent() {
	const byId = new Map(allAdvancements().map((a) => [a.id, a]));
	const events = [];
	for (const team of view.data.teams) {
		for (const [id, progress] of Object.entries(team.advancements)) {
			if (progress.done && byId.has(id)) events.push({ team, adv: byId.get(id), by: progress.by, at: progress.at });
		}
	}
	events.sort((a, b) => b.at - a.at);
	const items = events.slice(0, 15).map(({ team, adv, by, at }) =>
		el("li", {},
			slotNode(adv),
			el("span", {}, el("span", { style: { color: team.color } }, by), ` ${adv.title}`),
			el("span", { class: "when" }, timeAgo(at)),
		),
	);
	$("recent").replaceChildren(...(items.length ? items : [el("li", {}, "Nothing yet")]));
}

function renderTimer() {
	const timer = $("timer");
	const data = view.data;
	if (!data || data.elapsed == null) {
		timer.textContent = "";
		return;
	}
	const finishes = data.teams.map((t) => t.finishedIn).filter((t) => t != null);
	// Teams hidden by privacy never report a finish, so the clock keeps running for them.
	if (finishes.length === data.teams.length) {
		timer.textContent = formatDuration(Math.max(...finishes));
		return;
	}
	if (data.paused) {
		timer.textContent = `${formatDuration(data.elapsed)} (paused)`;
		return;
	}
	const sincePoll = Date.now() + view.clockOffset - data.now;
	timer.textContent = formatDuration(data.elapsed + sincePoll);
}

function render() {
	if (!view.data) return;
	if (view.focus !== "both" && !visibleTeams().some((t) => t.id === view.focus)) view.focus = "both";
	if (view.tab !== "all" && !view.data.categories.some((c) => c.id === view.tab)) view.tab = "all";
	hideTooltip();
	setTitle(view.data.title);
	renderTeams();
	renderControls();
	renderCategories();
	renderProgressive();
	renderRecent();
	renderTimer();
	renderViewer();
}

function renderViewer() {
	const own = ownTeam();
	let who;
	if (own) who = el("span", {}, "Viewing as ", el("span", { style: { color: own.color } }, own.name));
	else if (view.data.viewer === "@organizer") who = el("span", {}, "Organizer view");
	else who = el("span", {}, "Spectating");
	$("viewer").hidden = false;
	$("viewer").replaceChildren(who, el("button", { class: "button", onclick: logout }, "Log out"));
}

function setTitle(title) {
	if (!title) return;
	document.title = title;
	$("title").textContent = title;
}

// ---- login ----

function showLogin(error) {
	stopPolling();
	view.data = null;
	view.etag = null;
	$("race").hidden = true;
	$("viewer").hidden = true;
	$("login").hidden = false;
	$("login-error").textContent = error || "";
	$("timer").textContent = "";
	loadLoginTeams();
}

async function loadLoginTeams() {
	let login = { teams: [] };
	try {
		const response = await fetch("api/login", { cache: "no-cache" });
		login = await response.json();
	} catch (e) {
		$("login-error").textContent = "Server unreachable, reload to retry";
	}
	setTitle(login.title);
	const choices = [...login.teams];
	if (login.organizer) choices.push({ id: "@organizer", name: "Organizer" });
	if (!choices.some((c) => c.id === view.loginChoice)) view.loginChoice = choices.length ? choices[0].id : null;
	const renderButtons = () => $("login-teams").replaceChildren(...choices.map((choice) =>
		el("button", {
			type: "button",
			class: `button${view.loginChoice === choice.id ? " active" : ""}`,
			style: { color: view.loginChoice === choice.id ? choice.color : undefined },
			onclick: () => {
				view.loginChoice = choice.id;
				renderButtons();
				$("login-password").focus();
			},
		}, choice.name),
	));
	renderButtons();
	$("login-spectate").hidden = !login.spectate;
	$("login-password").focus();
}

function logIn(viewer, password) {
	view.auth = { viewer, password };
	$("login-password").value = "";
	startPolling();
}

$("login").addEventListener("submit", (event) => {
	event.preventDefault();
	if (!view.loginChoice) return;
	logIn(view.loginChoice, $("login-password").value.trim());
});

$("login-spectate").addEventListener("click", () => logIn("@spectator", ""));

function logout() {
	view.auth = null;
	localStorage.removeItem("rivals.auth");
	showLogin();
}

// ---- polling ----

function stopPolling() {
	clearTimeout(view.pollTimer);
	view.pollTimer = null;
}

function startPolling() {
	stopPolling();
	view.etag = null;
	poll();
}

async function poll() {
	const auth = view.auth;
	if (!auth) {
		showLogin();
		return;
	}
	try {
		const headers = {
			"X-Rivals-Viewer": encodeURIComponent(auth.viewer),
			"X-Rivals-Password": encodeURIComponent(auth.password),
		};
		if (view.etag) headers["If-None-Match"] = view.etag;
		const response = await fetch("api/state", { headers, cache: "no-cache" });
		if (auth !== view.auth) return;
		$("offline").hidden = true;
		if (response.status === 401) {
			view.auth = null;
			localStorage.removeItem("rivals.auth");
			showLogin(auth.viewer === "@spectator" ? "Spectating is turned off" : "Wrong password");
			return;
		}
		if (response.status === 200) {
			localStorage.setItem("rivals.auth", JSON.stringify(auth));
			view.etag = response.headers.get("ETag");
			view.data = await response.json();
			view.clockOffset = view.data.now - Date.now();
			$("login").hidden = true;
			$("race").hidden = false;
			render();
		}
	} catch (e) {
		if (auth !== view.auth) return;
		$("offline").hidden = false;
	}
	view.pollTimer = setTimeout(poll, POLL_MS);
}

setInterval(renderTimer, 1000);
if (view.auth) startPolling();
else showLogin();

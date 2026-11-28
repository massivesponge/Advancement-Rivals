"use strict";

const POLL_MS = 2000;
const MAX_TOOLTIP_MISSING = 24;

const view = {
	data: null,
	etag: null,
	clockOffset: 0,
	focus: localStorage.getItem("wight.focus") || "both",
	tab: localStorage.getItem("wight.tab") || "all",
	openDetails: new Set(),
	auth: loadAuth(),
	loginTeam: null,
	pollTimer: null,
};

function loadAuth() {
	try {
		const auth = JSON.parse(localStorage.getItem("wight.auth"));
		return auth && auth.team && auth.password ? auth : null;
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

// Only the viewer's own team has criterion detail; other teams only list done advancements.
function isOwn(team) {
	return team.id === view.data.viewer;
}

function ownTeam() {
	return view.data.teams.find(isOwn);
}

function allAdvancements() {
	return view.data.categories.flatMap((c) => c.advancements);
}

function focusTeams() {
	const teams = view.data.teams;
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

function layerNodes(layers) {
	return layers.flatMap((layer) => {
		const url = `url("tex/${layer.t}.png")`;
		const nodes = [el("div", { class: "layer", style: { backgroundImage: url } })];
		if (layer.c) {
			nodes.push(el("div", {
				class: "tint",
				style: { backgroundColor: layer.c, maskImage: url, webkitMaskImage: url },
			}));
		}
		return nodes;
	});
}

function iconNode(itemId, title) {
	const icon = view.data.icons[itemId];
	if (icon && icon.type === "flat") {
		return el("div", { class: "icon" }, layerNodes(icon.layers));
	}
	if (icon && icon.type === "cube") {
		return el("div", { class: "icon cube" },
			el("div", { class: "cube-inner" },
				el("div", { class: "face top" }, layerNodes(icon.top)),
				el("div", { class: "face left" }, layerNodes(icon.left)),
				el("div", { class: "face right" }, layerNodes(icon.right)),
			),
		);
	}
	return el("div", { class: "icon letter" }, (title || itemId.split(":").pop()).charAt(0).toUpperCase());
}

// ---- tooltip ----

const tooltip = $("tooltip");

function showTooltip(event, adv) {
	const parts = [
		el("div", { class: `title ${adv.frame}` }, adv.title),
		el("div", { class: "desc" }, adv.description),
	];
	const total = adv.criteria.length;
	for (const team of view.data.teams) {
		const progress = teamAdv(team, adv.id);
		let status;
		if (progress && progress.done) {
			status = `done by ${progress.by}, ${timeAgo(progress.at)}`;
		} else if (total > 1 && isOwn(team)) {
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
	const teams = view.data.teams;
	const total = adv.criteria.length;
	const dim = !focusTeams().some((t) => isDone(t, adv));
	const marks = el("div", { class: "marks" }, teams.map((team) => {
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
	const { teams, total, startedAt } = view.data;
	$("teams").replaceChildren(...teams.map((team) => {
		const percent = total ? Math.floor((team.done / total) * 100) : 0;
		const finished = team.finishedAt
			? el("div", { class: "finished" }, startedAt ? `Finished in ${formatDuration(team.finishedAt - startedAt)}` : "Finished!")
			: null;
		return el("div", { class: "panel team" },
			el("div", { class: "team-head" },
				el("h2", { class: "team-name", style: { color: team.color } }, team.name),
				el("div", { class: "team-count" }, `${team.done}/${total}`),
			),
			xpBar(total ? team.done / total : 0, team.color, `${percent}%`),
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
	const focusOptions = [{ id: "both", name: "All teams" }, ...view.data.teams];
	$("focus").replaceChildren(...focusOptions.map((option) =>
		el("button", {
			class: `button${view.focus === option.id ? " active" : ""}`,
			style: option.color ? { color: view.focus === option.id ? option.color : undefined } : {},
			onclick: () => {
				view.focus = option.id;
				localStorage.setItem("wight.focus", option.id);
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
				localStorage.setItem("wight.tab", tab.id);
				render();
			},
		}, tab.title),
	));
}

function renderCategories() {
	const categories = view.data.categories.filter((c) => view.tab === "all" || c.id === view.tab);
	$("categories").replaceChildren(...categories.map((category) => {
		const counts = view.data.teams.map((team) => {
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
	const teams = view.data.teams;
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
					const label = isOwn(team) || done ? `${count}/${total}` : "?";
					return el("div", { class: "prog-bar" },
						xpBar(count / total, team.color),
						el("b", { style: { color: team.color } }, label),
					);
				})),
			),
			el("div", { class: "criteria" }, adv.criteria.map(([name, label]) => {
				const own = ownTeam();
				const got = own && (isDone(own, adv) || hasCriterion(own, adv, name));
				return el("div", { class: got ? "all" : "" },
					own ? el("i", { title: own.name, style: { background: got ? own.color : "transparent" } }) : null,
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
	if (!view.data || !view.data.startedAt) {
		timer.textContent = "";
		return;
	}
	const finishes = view.data.teams.map((t) => t.finishedAt).filter(Boolean);
	const allDone = finishes.length === view.data.teams.length;
	const end = allDone ? Math.max(...finishes) : Date.now() + view.clockOffset;
	timer.textContent = formatDuration(end - view.data.startedAt);
}

function render() {
	if (!view.data) return;
	if (view.focus !== "both" && !view.data.teams.some((t) => t.id === view.focus)) view.focus = "both";
	if (view.tab !== "all" && !view.data.categories.some((c) => c.id === view.tab)) view.tab = "all";
	hideTooltip();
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
	$("viewer").hidden = !own;
	if (!own) return;
	$("viewer").replaceChildren(
		el("span", {}, "Viewing as ", el("span", { style: { color: own.color } }, own.name)),
		el("button", { class: "button", onclick: logout }, "Log out"),
	);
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
	let teams = [];
	try {
		const response = await fetch("api/teams", { cache: "no-cache" });
		teams = await response.json();
	} catch (e) {
		$("login-error").textContent = "Server unreachable, reload to retry";
	}
	if (!teams.some((t) => t.id === view.loginTeam)) view.loginTeam = teams.length ? teams[0].id : null;
	const renderButtons = () => $("login-teams").replaceChildren(...teams.map((team) =>
		el("button", {
			type: "button",
			class: `button${view.loginTeam === team.id ? " active" : ""}`,
			style: { color: view.loginTeam === team.id ? team.color : undefined },
			onclick: () => {
				view.loginTeam = team.id;
				renderButtons();
				$("login-password").focus();
			},
		}, team.name),
	));
	renderButtons();
	$("login-password").focus();
}

$("login").addEventListener("submit", (event) => {
	event.preventDefault();
	if (!view.loginTeam) return;
	view.auth = { team: view.loginTeam, password: $("login-password").value.trim() };
	$("login-password").value = "";
	startPolling();
});

function logout() {
	view.auth = null;
	localStorage.removeItem("wight.auth");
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
			"X-Wight-Team": encodeURIComponent(auth.team),
			"X-Wight-Password": encodeURIComponent(auth.password),
		};
		if (view.etag) headers["If-None-Match"] = view.etag;
		const response = await fetch("api/state", { headers, cache: "no-cache" });
		if (auth !== view.auth) return;
		$("offline").hidden = true;
		if (response.status === 401) {
			view.auth = null;
			localStorage.removeItem("wight.auth");
			showLogin("Wrong password");
			return;
		}
		if (response.status === 200) {
			localStorage.setItem("wight.auth", JSON.stringify(auth));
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

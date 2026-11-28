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
};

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
		} else if (total > 1) {
			status = `${countOf(team, adv)}/${total}`;
		} else {
			status = "not done";
		}
		parts.push(el("div", { style: { color: team.color } }, `${team.name}: ${status}`));
	}
	if (total > 1) {
		for (const team of focusTeams()) {
			if (isDone(team, adv)) continue;
			const missing = adv.criteria.filter(([name]) => !hasCriterion(team, adv, name)).map(([, label]) => label);
			const shown = missing.slice(0, MAX_TOOLTIP_MISSING).join(", ");
			const more = missing.length > MAX_TOOLTIP_MISSING ? ` and ${missing.length - MAX_TOOLTIP_MISSING} more` : "";
			parts.push(el("div", { class: "missing" }, `${team.name} missing: ${shown}${more}`));
		}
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
	return el("div", {
		class: `slot ${adv.frame}${dim ? " dim" : ""}`,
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
					const count = isDone(team, adv) ? total : countOf(team, adv);
					return el("div", { class: "prog-bar" },
						xpBar(count / total, team.color),
						el("b", { style: { color: team.color } }, `${count}/${total}`),
					);
				})),
			),
			el("div", { class: "criteria" }, adv.criteria.map(([name, label]) => {
				const owners = teams.map((team) => hasCriterion(team, adv, name));
				return el("div", { class: owners.every(Boolean) ? "all" : "" },
					teams.map((team, i) => el("i", { title: team.name, style: { background: owners[i] ? team.color : "transparent" } })),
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
}

// ---- polling ----

async function poll() {
	try {
		const headers = view.etag ? { "If-None-Match": view.etag } : {};
		const response = await fetch("api/state", { headers, cache: "no-cache" });
		$("offline").hidden = true;
		if (response.status === 200) {
			view.etag = response.headers.get("ETag");
			view.data = await response.json();
			view.clockOffset = view.data.now - Date.now();
			render();
		}
	} catch (e) {
		$("offline").hidden = false;
	}
	setTimeout(poll, POLL_MS);
}

setInterval(renderTimer, 1000);
poll();

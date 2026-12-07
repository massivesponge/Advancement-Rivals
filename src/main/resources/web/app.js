"use strict";

const POLL_MS = 2000;
const MAX_TOOLTIP_MISSING = 24;
const LOG_PAGE = 200;

// Set when this page is a saved snapshot (see saveHtml): data and images are embedded, no server.
const SNAPSHOT = window.RIVALS_SNAPSHOT || null;

const PAGES = [
	{ id: "race", title: "Race" },
	{ id: "players", title: "Players" },
	{ id: "log", title: "Log" },
];

const view = {
	// data is what is rendered: raw from the server, or raw rewound to an earlier moment.
	raw: null,
	data: null,
	etag: null,
	clockOffset: 0,
	focus: localStorage.getItem("rivals.focus") || "both",
	tab: localStorage.getItem("rivals.tab") || "all",
	page: localStorage.getItem("rivals.page") || "race",
	// Log filters: one player (lowercase name) or all, every criterion or completed advancements only.
	logPlayer: null,
	logKind: localStorage.getItem("rivals.logKind") || "all",
	logLimit: LOG_PAGE,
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

function formatTime(at) {
	return new Date(at).toLocaleString(undefined, {
		weekday: "short", month: "short", day: "numeric", hour: "2-digit", minute: "2-digit",
	});
}

// Fallback for criteria the server sent no label for (alternatives in an OR group).
function criterionLabel(adv, name) {
	const known = adv.criteria.find(([id]) => id === name);
	if (known) return known[1];
	const path = name.slice(name.indexOf(":") + 1).split("/").pop();
	return path.split("_").filter(Boolean).map((w) => w[0].toUpperCase() + w.slice(1)).join(" ");
}

// ---- progress log and contributions ----

/**
 * Every visible event, newest first. Teams shown in full give one event per criterion
 * (each biome, mob, food...), others only the completed advancements.
 */
function progressLog(teams) {
	const byId = new Map(allAdvancements().map((a) => [a.id, a]));
	const events = [];
	for (const team of teams) {
		for (const [id, progress] of Object.entries(team.advancements)) {
			const adv = byId.get(id);
			if (!adv) continue;
			const total = adv.criteria.length;
			if (progress.got) {
				const got = Object.entries(progress.got).sort((a, b) => a[1].at - b[1].at);
				got.forEach(([name, earned], i) => events.push({
					team, adv, by: earned.by, at: earned.at, total,
					criterion: total > 1 ? criterionLabel(adv, name) : null,
					count: Math.min(i + 1, total),
					// Same rule as the server: the latest criterion completed it.
					completes: progress.done && i === got.length - 1,
				}));
			} else if (progress.done) {
				events.push({ team, adv, by: progress.by, at: progress.at, total, criterion: null, count: total, completes: true });
			}
		}
	}
	return events.sort((a, b) => b.at - a.at);
}

/** Per player of a team: advancements they completed and criteria they earned first. */
function playerStats(team) {
	const byId = new Map(allAdvancements().map((a) => [a.id, a]));
	const stats = new Map();
	const of = (name) => {
		const key = name.toLowerCase();
		if (!stats.has(key)) {
			stats.set(key, { key, name, member: false, online: false, done: 0, challenges: 0, criteria: 0, progressive: new Map() });
		}
		return stats.get(key);
	};
	for (const m of team.members) Object.assign(of(m.name), { name: m.name, member: true, online: m.online });
	for (const [id, progress] of Object.entries(team.advancements)) {
		const adv = byId.get(id);
		if (!adv) continue;
		if (progress.done) {
			const player = of(progress.by);
			player.done++;
			if (adv.frame === "challenge") player.challenges++;
		}
		for (const earned of Object.values(progress.got || {})) {
			const player = of(earned.by);
			player.criteria++;
			if (adv.criteria.length > 1) player.progressive.set(adv, (player.progressive.get(adv) || 0) + 1);
		}
	}
	return [...stats.values()].sort((a, b) => b.done - a.done || b.criteria - a.criteria || a.name.localeCompare(b.name));
}

/** Server time "now", or the moment the page is rewound to. */
function nowMs() {
	return rewind.at != null ? rewind.at : Date.now() + view.clockOffset;
}

function timeAgo(at) {
	const seconds = Math.max(0, Math.floor((nowMs() - at) / 1000));
	if (seconds < 60) return `${seconds}s ago`;
	if (seconds < 3600) return `${Math.floor(seconds / 60)}m ago`;
	return `${Math.floor(seconds / 3600)}h ago`;
}

// ---- icons ----

// Icons are rendered by the server like the in-game inventory (64px PNGs, shown at 32px).
function letterIcon(itemId, title) {
	return el("div", { class: "icon letter" }, (title || itemId.split(":").pop()).charAt(0).toUpperCase());
}

function iconUrl(itemId) {
	const [namespace, path] = itemId.includes(":") ? itemId.split(":") : ["minecraft", itemId];
	return `icon/${namespace}/${path}.png`;
}

function frameUrl(frame, obtained) {
	return `tex/gui/sprites/advancements/${frame}_frame_${obtained ? "obtained" : "unobtained"}.png`;
}

function avatarUrl(name, size) {
	return `https://mc-heads.net/avatar/${encodeURIComponent(name)}/${size}`;
}

/** In a snapshot, the embedded copy of an image; otherwise the URL itself. */
function asset(url) {
	return (SNAPSHOT && SNAPSHOT.assets[url]) || url;
}

function iconNode(itemId, title) {
	if (!view.data.texturesReady) return letterIcon(itemId, title);
	return el("img", {
		class: "icon",
		src: asset(iconUrl(itemId)),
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
	const frame = `url("${asset(frameUrl(adv.frame, !dim))}")`;
	return el("div", {
		class: `slot ${adv.frame}${dim ? " dim" : ""}${framed ? " framed" : ""}`,
		style: framed ? { backgroundImage: frame } : {},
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
					el("img", { src: asset(avatarUrl(m.name, 16)), alt: "", onerror: (e) => e.target.remove() }),
					m.name,
					el("i", { class: "dot" }),
				),
			)),
		);
	}));
}

function setPage(page) {
	view.page = page;
	localStorage.setItem("rivals.page", page);
	render();
	window.scrollTo(0, 0);
}

function renderControls() {
	$("pages").replaceChildren(...PAGES.map((page) =>
		el("button", { class: `button${view.page === page.id ? " active" : ""}`, onclick: () => setPage(page.id) }, page.title),
	));
	const teams = visibleTeams();
	const focusOptions = teams.length > 1 ? [{ id: "both", name: "All teams" }, ...teams] : [];
	$("focus").replaceChildren(...focusOptions.map((option) =>
		el("button", {
			class: `button${view.focus === option.id ? " active" : ""}`,
			style: option.color ? { color: view.focus === option.id ? option.color : undefined } : {},
			onclick: () => {
				view.focus = option.id;
				localStorage.setItem("rivals.focus", option.id);
				view.logLimit = LOG_PAGE;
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

function playerCard(team, player, teamDone) {
	const detailed = showsCriteria(team);
	const share = teamDone ? player.done / teamDone : 0;
	const progressive = [...player.progressive.entries()].sort((a, b) => b[1] - a[1]);
	return el("div", { class: `player${player.member ? "" : " former"}` },
		el("div", { class: "player-head" },
			el("img", { src: asset(avatarUrl(player.name, 32)), alt: "", onerror: (e) => e.target.remove() }),
			el("div", {},
				el("div", { class: "player-name" }, player.name),
				el("div", { class: "player-sub" }, player.member ? (player.online ? "online" : "offline") : "not on the team anymore"),
			),
			el("div", { class: "player-count", title: "Advancements completed" }, player.done),
		),
		xpBar(share, team.color, `${Math.round(share * 100)}% of the team's advancements`),
		el("div", { class: "player-stats" },
			el("span", {}, `${player.challenges} challenge${player.challenges === 1 ? "" : "s"}`),
			detailed ? el("span", { title: "Criteria earned first, including every biome, mob, food..." }, `${player.criteria} criteria`) : null,
		),
		progressive.length ? el("ul", { class: "player-prog" }, progressive.map(([adv, count]) =>
			el("li", {}, slotNode(adv), el("span", {}, adv.title), el("b", {}, `${count}/${adv.criteria.length}`)),
		)) : null,
		el("button", {
			class: "button small",
			onclick: () => {
				view.logPlayer = player.key;
				view.logLimit = LOG_PAGE;
				setPage("log");
			},
		}, "View log"),
	);
}

function renderPlayers() {
	const teams = focusTeams();
	const panels = teams.map((team) => {
		const players = playerStats(team);
		return el("div", { class: "panel" },
			el("div", { class: "panel-head" },
				el("h2", { style: { color: team.color } }, team.name),
				showsCriteria(team) ? null : el("span", { class: "note" }, "Only completed advancements are visible for this team"),
			),
			el("div", { class: "players" }, players.map((p) => playerCard(team, p, team.done))),
		);
	});
	$("page-players").replaceChildren(...(panels.length ? panels : [el("div", { class: "panel" }, "No team progress is visible to you")]));
}

function filteredLog() {
	let events = progressLog(focusTeams());
	if (view.logKind === "done") events = events.filter((e) => e.completes);
	if (view.logPlayer) events = events.filter((e) => e.by.toLowerCase() === view.logPlayer);
	return events;
}

function renderLog() {
	const all = progressLog(focusTeams());
	const detailed = focusTeams().some(showsCriteria);
	if (!detailed) view.logKind = "done";

	// Player filter: everyone who shows up in the log, in team order.
	const players = new Map();
	for (const team of focusTeams()) {
		for (const p of playerStats(team)) if (!players.has(p.key)) players.set(p.key, { ...p, color: team.color });
	}
	if (view.logPlayer && !players.has(view.logPlayer)) view.logPlayer = null;
	const playerButton = (key, label, color) => el("button", {
		class: `button small${view.logPlayer === key ? " active" : ""}`,
		style: { color: view.logPlayer === key ? color : undefined },
		onclick: () => {
			view.logPlayer = key;
			view.logLimit = LOG_PAGE;
			render();
		},
	}, label);
	$("log-players").replaceChildren(
		playerButton(null, "All players"),
		...[...players.values()].map((p) => playerButton(p.key, p.name, p.color)),
	);

	const kinds = detailed ? [{ id: "all", title: "Everything" }, { id: "done", title: "Advancements only" }] : [];
	$("log-kind").replaceChildren(...kinds.map((kind) => el("button", {
		class: `button small${view.logKind === kind.id ? " active" : ""}`,
		onclick: () => {
			view.logKind = kind.id;
			view.logLimit = LOG_PAGE;
			localStorage.setItem("rivals.logKind", kind.id);
			render();
		},
	}, kind.title)));

	const events = filteredLog();
	const completed = events.filter((e) => e.completes).length;
	$("log-summary").textContent = all.length
		? `${events.length} entr${events.length === 1 ? "y" : "ies"}, ${completed} advancement${completed === 1 ? "" : "s"} completed`
		: "";

	let lastDay = null;
	const items = [];
	for (const e of events.slice(0, view.logLimit)) {
		const day = new Date(e.at).toDateString();
		if (day !== lastDay) {
			lastDay = day;
			items.push(el("li", { class: "day" }, new Date(e.at).toLocaleDateString(undefined, { weekday: "long", month: "long", day: "numeric" })));
		}
		const what = e.criterion
			? [` ${e.adv.title}: `, el("span", { class: "crit" }, e.criterion), ` (${e.count}/${e.total})`]
			: [` ${e.adv.title}`];
		items.push(el("li", { class: e.completes ? `completes ${e.adv.frame}` : "" },
			slotNode(e.adv),
			el("span", {}, el("span", { style: { color: e.team.color } }, e.by), ...what, e.completes && e.criterion ? " completed!" : null),
			el("span", { class: "when", title: new Date(e.at).toLocaleString() }, formatTime(e.at)),
		));
	}
	$("log").replaceChildren(...(items.length ? items : [el("li", {}, "Nothing yet")]));
	const more = events.length - view.logLimit;
	$("log-more").hidden = more <= 0;
	$("log-more").textContent = `Show more (${Math.max(0, more)} left)`;
}

$("log-more").addEventListener("click", () => {
	view.logLimit += LOG_PAGE * 5;
	renderLog();
});

$("recent-more").addEventListener("click", () => setPage("log"));

function csvCell(value) {
	const text = value == null ? "" : String(value);
	return /[",\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text;
}

$("log-download").addEventListener("click", () => {
	const header = ["time", "team", "player", "advancement", "criterion", "count", "total", "completed"];
	const rows = filteredLog().reverse().map((e) => [
		new Date(e.at).toISOString(), e.team.name, e.by, e.adv.title, e.criterion, e.count, e.total, e.completes ? "yes" : "",
	]);
	const csv = [header, ...rows].map((row) => row.map(csvCell).join(",")).join("\n");
	const link = el("a", {
		href: URL.createObjectURL(new Blob([csv], { type: "text/csv" })),
		download: `${(view.data.title || "rivals").replace(/[^\w-]+/g, "_")}-log.csv`,
	});
	link.click();
	URL.revokeObjectURL(link.href);
});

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
	if (rewind.at != null) {
		const times = rewind.times;
		const atStart = !times.length || rewind.at < times[0];
		// Pauses are not known per moment, so only the start has a race time.
		timer.textContent = atStart ? (data.elapsed != null ? formatDuration(0) : "") : formatTime(rewind.at);
		return;
	}
	if (data.paused || SNAPSHOT) {
		timer.textContent = `${formatDuration(data.elapsed)}${data.paused ? " (paused)" : ""}`;
		return;
	}
	const sincePoll = Date.now() + view.clockOffset - data.now;
	timer.textContent = formatDuration(data.elapsed + sincePoll);
}

function render() {
	if (!view.data) return;
	if (view.focus !== "both" && !visibleTeams().some((t) => t.id === view.focus)) view.focus = "both";
	if (view.tab !== "all" && !view.data.categories.some((c) => c.id === view.tab)) view.tab = "all";
	if (!PAGES.some((p) => p.id === view.page)) view.page = "race";
	hideTooltip();
	setTitle(view.data.title);
	renderTeams();
	renderControls();
	for (const page of PAGES) $(`page-${page.id}`).hidden = view.page !== page.id;
	// Only the visible page is rendered; the log can be thousands of entries.
	if (view.page === "race") {
		renderCategories();
		renderProgressive();
		renderRecent();
	} else if (view.page === "players") {
		renderPlayers();
	} else {
		renderLog();
	}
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
	const rewindButton = el("button", {
		class: `button${rewind.open ? " active" : ""}`,
		title: "Show the race as it was at any earlier moment, e.g. the start",
		onclick: toggleRewind,
	}, "Rewind");
	if (SNAPSHOT) {
		$("viewer").replaceChildren(who, el("span", { class: "saved" }, `Saved ${formatTime(SNAPSHOT.savedAt)}`), rewindButton);
		return;
	}
	$("viewer").replaceChildren(
		who,
		rewindButton,
		el("button", {
			class: "button",
			title: "Download this page as one HTML file that works offline, exactly as you see it now",
			onclick: (e) => saveHtml(e.currentTarget),
		}, "Save as HTML"),
		el("button", { class: "button", onclick: logout }, "Log out"),
	);
}

// ---- save as HTML ----

async function fetchText(url) {
	const response = await fetch(url, { cache: "no-cache" });
	if (!response.ok) throw new Error(`${url}: HTTP ${response.status}`);
	return response.text();
}

/** The file at {@code url} as a data: URL, or null if it can't be loaded (e.g. offline heads). */
async function dataUrl(url) {
	try {
		const response = await fetch(url);
		if (!response.ok) return null;
		const blob = await response.blob();
		return await new Promise((resolve, reject) => {
			const reader = new FileReader();
			reader.onload = () => resolve(reader.result);
			reader.onerror = reject;
			reader.readAsDataURL(blob);
		});
	} catch (e) {
		return null;
	}
}

/** Every image the snapshot can show: icons, frames and the heads of everyone in the data. */
function snapshotImageUrls(data) {
	const urls = new Set();
	if (data.texturesReady) {
		for (const category of data.categories) {
			urls.add(iconUrl(category.icon));
			for (const adv of category.advancements) urls.add(iconUrl(adv.icon));
		}
		for (const frame of ["task", "goal", "challenge"]) {
			urls.add(frameUrl(frame, true));
			urls.add(frameUrl(frame, false));
		}
	}
	const names = new Set();
	for (const team of data.teams) {
		for (const member of team.members) names.add(member.name);
		for (const progress of Object.values(team.advancements)) {
			if (progress.by) names.add(progress.by);
			for (const earned of Object.values(progress.got || {})) names.add(earned.by);
		}
	}
	for (const name of names) {
		urls.add(avatarUrl(name, 16));
		urls.add(avatarUrl(name, 32));
	}
	return [...urls];
}

// Embedded text must not close the <script> tag it sits in.
const scriptSafe = (text) => text.replace(/<\/(script)/gi, "<\\/$1");

/**
 * Downloads the page as one self-contained HTML file: the race exactly as this login sees it
 * (so privacy carries over), with the font, icons and heads embedded. No passwords are included.
 */
async function saveHtml(button) {
	const label = button.textContent;
	button.disabled = true;
	button.textContent = "Saving...";
	try {
		// The full data, so the saved page can be rewound too.
		const data = view.raw;
		const [html, css, js, font, favicon] = await Promise.all([
			fetchText("index.html"), fetchText("style.css"), fetchText("app.js"), dataUrl("Monocraft.ttf"), dataUrl("favicon.png"),
		]);
		const assets = {};
		await Promise.all(snapshotImageUrls(data).map(async (url) => {
			const embedded = await dataUrl(url);
			if (embedded) assets[url] = embedded;
		}));
		const savedAt = Date.now() + view.clockOffset;
		const snapshot = JSON.stringify({ savedAt, state: data, assets }).replace(/</g, "\\u003c");
		const style = font ? css.replace('url("Monocraft.ttf")', () => `url("${font}")`) : css;
		// Function replacements, so "$" in the embedded code is not read as a pattern.
		const page = html
			.replace(/<link rel="icon"[^>]*>/, () => (favicon ? `<link rel="icon" type="image/png" href="${favicon}">` : ""))
			.replace(/<link rel="stylesheet"[^>]*>/, () => `<style>\n${style}\n</style>`)
			.replace(/<script src="app.js"><\/script>/, () =>
				`<script>window.RIVALS_SNAPSHOT = ${snapshot};</script>\n<script>\n${scriptSafe(js)}\n</script>`);
		const date = new Date(savedAt);
		const day = [date.getFullYear(), date.getMonth() + 1, date.getDate()].map((n) => String(n).padStart(2, "0")).join("-");
		const link = el("a", {
			href: URL.createObjectURL(new Blob([page], { type: "text/html" })),
			download: `${(data.title || "rivals").replace(/[^\w-]+/g, "_")}-${day}.html`,
		});
		document.body.append(link);
		link.click();
		link.remove();
		setTimeout(() => URL.revokeObjectURL(link.href), 10000);
	} catch (e) {
		alert(`Could not save the page: ${e.message}`);
	} finally {
		button.disabled = false;
		button.textContent = label;
	}
}

function setTitle(title) {
	if (!title) return;
	document.title = title;
	$("title").textContent = title;
}

// ---- login ----

function showLogin(error) {
	stopPolling();
	view.raw = null;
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
			view.raw = await response.json();
			view.clockOffset = view.raw.now - Date.now();
			$("login").hidden = true;
			$("race").hidden = false;
			applyData();
		}
	} catch (e) {
		if (auth !== view.auth) return;
		$("offline").hidden = false;
	}
	view.pollTimer = setTimeout(poll, POLL_MS);
}

function showSnapshot() {
	view.raw = SNAPSHOT.state;
	// "5m ago" stays relative to when the snapshot was saved.
	view.clockOffset = SNAPSHOT.savedAt - Date.now();
	$("login").hidden = true;
	$("race").hidden = false;
	applyData();
}

// ---- rewind ----

const REWIND_PLAY_MS = 30000; // a full replay takes about 30 seconds
const REWIND_MIN_TICK_MS = 50;

// at: null when live, otherwise the moment shown (everything earned at or before it).
// times: every distinct moment something was earned, oldest first.
const rewind = { open: false, barHidden: false, at: null, times: [], playTimer: null };

/** Re-derives the shown data from the raw data and renders. */
function applyData() {
	if (!view.raw) return;
	rewind.times = eventTimes(view.raw);
	view.data = rewind.at == null ? view.raw : rewound(view.raw, rewind.at);
	render();
	updateRewindBar();
}

function eventTimes(data) {
	const times = new Set();
	for (const team of data.teams) {
		for (const progress of Object.values(team.advancements)) {
			if (progress.done) times.add(progress.at);
			for (const earned of Object.values(progress.got || {})) times.add(earned.at);
		}
	}
	return [...times].sort((a, b) => a - b);
}

/**
 * The race as it was at {@code at}: only what was earned by then. Teams that this login only
 * sees as a count (privacy "summary") have no history, so they show as hidden.
 */
function rewound(data, at) {
	const byId = new Map(data.categories.flatMap((c) => c.advancements).map((a) => [a.id, a]));
	const teams = data.teams.map((team) => {
		if (!showsCompleted(team)) {
			return showsCount(team) ? { ...team, visibility: "hidden", done: undefined, finished: false, finishedIn: undefined } : team;
		}
		const advancements = {};
		let done = 0;
		for (const [id, progress] of Object.entries(team.advancements)) {
			const isDone = !!progress.done && progress.at <= at;
			if (isDone) done++;
			if (!progress.got) {
				if (isDone) advancements[id] = progress;
				continue;
			}
			const got = Object.fromEntries(Object.entries(progress.got).filter(([, earned]) => earned.at <= at));
			const gotCount = Object.keys(got).length;
			if (!isDone && !gotCount) continue;
			const total = byId.has(id) ? byId.get(id).criteria.length : gotCount;
			const entry = { done: isDone, count: isDone ? progress.count : Math.min(gotCount, progress.count, total), got };
			if (isDone) Object.assign(entry, { by: progress.by, at: progress.at });
			advancements[id] = entry;
		}
		const finished = !!team.finished && done >= data.total;
		return { ...team, advancements, done, finished, finishedIn: finished ? team.finishedIn : undefined };
	});
	return { ...data, teams };
}

/** Slider position: how many moments are shown. The last position is live. */
function rewindIndex() {
	const times = rewind.times;
	if (rewind.at == null) return times.length;
	let i = 0;
	while (i < times.length && times[i] <= rewind.at) i++;
	return i;
}

function rewindTo(index) {
	const times = rewind.times;
	index = Math.max(0, Math.min(times.length, index));
	// Live is only reached with "Live"; the end of the slider is the last moment, frozen.
	rewind.at = index === 0 ? (times.length ? times[0] - 1 : 0) : times[index - 1];
	applyData();
}

function stopPlaying() {
	clearInterval(rewind.playTimer);
	rewind.playTimer = null;
}

function togglePlay() {
	if (rewind.playTimer) {
		stopPlaying();
		updateRewindBar();
		return;
	}
	if (rewindIndex() >= rewind.times.length) rewindTo(0);
	const count = Math.max(1, rewind.times.length);
	const tick = Math.max(REWIND_MIN_TICK_MS, REWIND_PLAY_MS / count);
	const step = Math.max(1, Math.round((count * tick) / REWIND_PLAY_MS));
	rewind.playTimer = setInterval(() => {
		const next = rewindIndex() + step;
		if (next >= rewind.times.length) stopPlaying();
		rewindTo(next);
	}, tick);
	updateRewindBar();
}

function openRewind(at, barHidden) {
	rewind.open = true;
	rewind.barHidden = barHidden;
	rewind.at = at;
	applyData();
}

function closeRewind() {
	stopPlaying();
	rewind.open = false;
	rewind.at = null;
	applyData();
}

/** Rewind button: opens at the start of the race, shows a hidden bar again, or goes back to live. */
function toggleRewind() {
	if (!rewind.open) {
		const times = eventTimes(view.raw);
		openRewind(times.length ? times[0] - 1 : 0, false);
	} else if (rewind.barHidden) {
		rewind.barHidden = false;
		updateRewindBar();
	} else {
		closeRewind();
	}
}

const rewindBar = {};

function buildRewindBar() {
	const button = (label, title, onclick) => el("button", { class: "button small", type: "button", title, onclick }, label);
	rewindBar.slider = el("input", {
		type: "range",
		min: "0",
		oninput: (e) => {
			stopPlaying();
			rewindTo(Number(e.target.value));
		},
	});
	rewindBar.play = button("Play", "Replay the race from here", togglePlay);
	rewindBar.label = el("span", { class: "rewind-label" });
	$("rewind").replaceChildren(
		el("div", { class: "button-row" },
			button("Start", "Before anything was earned", () => { stopPlaying(); rewindTo(0); }),
			button("<", "One step back", () => { stopPlaying(); rewindTo(rewindIndex() - 1); }),
			rewindBar.play,
			button(">", "One step forward", () => { stopPlaying(); rewindTo(rewindIndex() + 1); }),
		),
		rewindBar.slider,
		rewindBar.label,
		el("div", { class: "button-row" },
			button("Hide", "Hide this bar, e.g. for recording. Press R or click Rewind to show it again", () => {
				rewind.barHidden = true;
				updateRewindBar();
			}),
			button("Live", "Back to the current state", closeRewind),
		),
	);
}

function updateRewindBar() {
	$("rewind").hidden = !rewind.open || rewind.barHidden;
	if (!rewind.open) return;
	const index = rewindIndex();
	const count = rewind.times.length;
	rewindBar.slider.max = String(count);
	rewindBar.slider.value = String(index);
	rewindBar.play.textContent = rewind.playTimer ? "Pause" : "Play";
	rewindBar.label.textContent = index === 0
		? `Start of the race (0/${count})`
		: `${formatTime(rewind.at)} (${index}/${count})`;
}

/** ?rewind=start or ?rewind=<date/time> opens the page rewound, with the bar hidden. */
function rewindFromUrl() {
	const param = new URLSearchParams(location.search).get("rewind");
	if (!param) return;
	const at = param === "start" ? -Infinity : Date.parse(param);
	if (Number.isNaN(at)) return;
	rewind.open = true;
	rewind.barHidden = true;
	rewind.at = at;
}

document.addEventListener("keydown", (e) => {
	if (e.key !== "r" && e.key !== "R") return;
	if (e.ctrlKey || e.metaKey || e.altKey || e.target.closest("input, textarea")) return;
	if (!view.raw || !rewind.open) return;
	rewind.barHidden = !rewind.barHidden;
	updateRewindBar();
});

buildRewindBar();
rewindFromUrl();

setInterval(renderTimer, 1000);
if (SNAPSHOT) showSnapshot();
else if (view.auth) startPolling();
else showLogin();

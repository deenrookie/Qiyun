const $ = (s) => document.querySelector(s),
  dialog = $("#modal"),
  files = $("#files"),
  pick = $("#pick");
const esc = (s) =>
  String(s ?? "").replace(
    /[&<>"']/g,
    (c) =>
      ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[
        c
      ],
  );
const icon = (name, n = 19) =>
  `<svg aria-hidden="true" width="${n}" height="${n}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">${icons[name]}</svg>`;
document
  .querySelectorAll("[data-icon]")
  .forEach((b) => (b.innerHTML = icon(b.dataset.icon)));
const bytes = (n) => {
  let i = 0;
  while (n >= 1024 && i < 4) {
    n /= 1024;
    i++;
  }
  return +n.toFixed(1) + " " + ["B", "KB", "MB", "GB", "TB"][i];
};
const date = (t) => new Date(t * 1000).toLocaleDateString(qLocale);
function toast(text) {
  let el = $("#toast");
  el.textContent = text;
  el.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => (el.hidden = true), 3200);
}
function fail(e) {
  const box = dialog.open && $(".msg");
  if (box) box.textContent = e.message;
  else toast(e.message);
}
async function request(url, method, body) {
  const r = await fetch(url, {
    method,
    headers: {
      "X-Qiyun": "1",
      "Content-Type":
        method === "PUT" ? "application/octet-stream" : "application/json",
    },
    body,
  });
  if (r.status === 401) {
    dialog.close();
    $("#login").hidden = false;
    $("#home").hidden = true;
    me = null;
    seq++;
    tasks = [];
    mode = "timeline";
    parent = "";
    page = 0;
    query = "";
    filter = "";
    items = [];
    summary = {};
    opsData = null;
    clearSelection();
    clearInterval(stream);
    files.replaceChildren();
    $("nav").replaceChildren();
    $("#search").value = "";
  }
  const out = await r
    .json()
    .catch(() => ({ error: qText("服务返回异常 ") + r.status }));
  if (!r.ok) throw Error(qText(out.error) || qText("网络请求失败"));
  return out;
}
const api = (action, arg = {}) =>
  request("/api", "POST", JSON.stringify({ action, ...arg }));
function releaseVideo() {
  const player = dialog.querySelector("media-player");
  if (player) {
    player.querySelector("video")?.pause();
    player.destroy();
  }
}
function modal(title, body, style = "") {
  releaseVideo();
  dialog.className = style;
  dialog.dataset.panel = style;
  dialog.innerHTML = `<div class="head"><h2 class="grow">${esc(title)}</h2><button data-act="close" title="${qText("关闭")}">${icon("X")}</button></div>${body}<div class="msg" role="alert"></div>`;
  if (!dialog.open) dialog.showModal();
  dialog.querySelector("input")?.focus();
}
dialog.onclose = () => {
  if (!dialog.open) {
    releaseVideo();
    dialog.replaceChildren();
  }
};
dialog.onclick = (e) => {
  if (
    !dialog.querySelector("#generate:disabled") &&
    e.target === dialog &&
    (e.clientX < dialog.getBoundingClientRect().left ||
      e.clientX > dialog.getBoundingClientRect().right ||
      e.clientY < dialog.getBoundingClientRect().top ||
      e.clientY > dialog.getBoundingClientRect().bottom)
  )
    dialog.close();
};
const row = (a, i, s, cls = "", id = "") =>
  `<button class="row ${cls}" data-act="${a}" data-id="${id}">${icon(i)}${esc(s)}</button>`;
const link = (f) =>
  `<a class="row" href="/file/${f.id}?download" download>${icon("Download")}${qText("下载原件")}</a>`;
const field = (label, name, value = "", type = "text") =>
  `<label>${label}<input name="${name}" type="${type}" required value="${esc(value)}" ${type === "password" ? 'minlength="10"' : ""}></label>`;
function form(title, body, fn, submit = qText("确定"), danger = "") {
  modal(
    title,
    `<form id="edit">${body}<div class="foot"><button type="button" data-act="close">${qText("取消")}</button><button class="primary ${danger}">${submit}</button></div></form>`,
  );
  $("#edit").onsubmit = async (e) => {
    e.preventDefault();
    const b = e.target.querySelector(".primary");
    b.disabled = true;
    try {
      await fn(Object.fromEntries(new FormData(e.target)));
      dialog.close();
      await render();
    } catch (err) {
      fail(err);
    } finally {
      b.disabled = false;
    }
  };
}

const views = {
  timeline: ["Aperture", qText("时光")],
  explore: ["Compass", qText("探索")],
  albums: ["Album", qText("相册")],
  album: ["Album", qText("相册")],
  star: ["Heart", qText("个人收藏")],
  family: ["Users", qText("家庭共享")],
  all: ["Folder", qText("所有文件")],
  recent: ["Clock3", qText("最近上传")],
  image: ["Image", qText("照片")],
  video: ["Film", qText("视频")],
  audio: ["Music", qText("音乐")],
  doc: ["FileText", qText("其他文件")],
  trash: ["Trash2", qText("回收站")],
  sealed: ["LockKeyhole", qText("私密空间")],
  vault: ["Shield", qText("保险库")],
  search: ["Search", qText("搜索结果")],
  best: ["Heart", qText("每日优选")],
  category: ["Album", qText("智能分类")],
  semantic: ["Search", qText("画面搜索")],
  ocr: ["Search", qText("照片文字")],
  person: ["Users", qText("人物相册")],
  ops: ["LayoutDashboard", qText("管理后台")],
};
let mode = "timeline",
  parent = "",
  me,
  query = "",
  page = 0,
  items = [],
  seq = 0,
  selected,
  toastTimer,
  tasks = [],
  running = false,
  layout = localStorage.getItem("qyView") || "flow",
  fileLayout = localStorage.getItem("qyFiles") || "list",
  sort = "date",
  filter = "",
  chosen = new Set(),
  selecting = false,
  summary = {},
  panel = "overview",
  paused = false,
  stream,
  opsData,
  logFilter = "",
  memory = "",
  timer,
  zoom = 1,
  focusPoint,
  observer;
const nav = (k) =>
  row("nav", views[k][0], views[k][1], mode === k ? "active" : "", k);
const btn = (act, i, text = "", id = "", cl = "", title = "", caption = "") =>
  `<button class="${cl}" ${caption ? `data-caption="${esc(caption)}"` : ""} data-act="${act}" data-id="${esc(id)}" title="${esc(title || text)}" aria-label="${esc(title || text || act)}">${i ? icon(i, 17) : ""}${esc(text)}</button>`;
const opt = (options, val) =>
  Object.entries(options)
    .map(
      ([k, v]) =>
        `<option value="${esc(k)}" ${k === val ? "selected" : ""}>${esc(v)}</option>`,
    )
    .join("");
const stamp = (t) =>
  t ? new Date(t * 1000).toLocaleString(qLocale, { hour12: false }) : "—";
const day = (t) => new Date(t * 1000).toLocaleDateString("sv-SE");
const thumb = (id) => `<img loading="lazy" alt="" src="/thumb/${id}">`;
const badge = (name, cls = "") =>
  `<span class="badge ${cls}">${esc(name)}</span>`;
function group(arr, key) {
  const map = new Map();
  for (const f of arr) {
    const k = key(f);
    if (!map.has(k)) map.set(k, []);
    map.get(k).push(f);
  }
  return [...map];
}
let transferStart = 0,
  transferBaseline = 0;
function syncStatus() {
  const rest = tasks.filter((t) => !t.done);
  const err = rest.some((t) => t.err);
  $("#queue").innerHTML =
    `<span class="transfers">${icon("ArrowUpDown", 17)}</span><i class="dot ${err ? "bad" : rest.length ? "moving" : ""}"></i>${err ? qText("上传异常") : rest.length ? qText("上传中 · ") + rest.length : qText("已连接")}${icon("ChevronDown", 13)}`;
  const el = $("#jobsDock");
  el.hidden = !running;
  if (running) {
    const t = rest.find((t) => !t.err);
    const done = tasks.length - rest.length - transferBaseline;
    const seconds = (performance.now() - transferStart) / 1000;
    if (t && tasks.length - transferBaseline > 1 && me?.batchV1) {
      const speed = done / seconds;
      const eta = Math.ceil(rest.length / speed);
      const rate =
        seconds >= 1 && done > 0
          ? " · " +
            speed.toFixed(1) +
            "/s · ~" +
            Math.floor(eta / 60) +
            ":" +
            String(eta % 60).padStart(2, "0")
          : "";
      el.innerHTML = `<button data-act="queue">${icon("CloudUpload")}<span class="ellipsis grow">${esc(t.name)}</span>${done}/${tasks.length - transferBaseline}${rate}</button><progress max="${tasks.length - transferBaseline}" value="${done + t.pos / Math.max(t.size, 1)}"></progress>`;
    } else if (t)
      el.innerHTML = `<button data-act="queue">${icon("CloudUpload")}<span class="ellipsis grow">${esc(t.name)}</span>${Math.floor((100 * t.pos) / Math.max(1, t.size))}%</button><progress max="${t.size || 1}" value="${t.pos}"></progress>`;
  }
}
function chromeUI() {
  const a = `<span class="avatar">${esc(Array.from(me.name)[0].toUpperCase())}</span>`;
  $("#profile").innerHTML =
    a +
    `<span class="ellipsis">${esc(me.name)}<small>${me.admin ? qText("管理员") : qText("家庭成员")}</small></span>`;
  $("#mobileProfile").innerHTML = a;
  const albums = summary.albums
    .slice(0, 5)
    .map(
      (x) =>
        `<button class="row ${mode === "album" && parent === x.id ? "active" : ""}" data-act="album" data-id="${x.id}">${x.cover ? thumb(x.cover) : icon("Album")}<span class="ellipsis grow">${esc(x.name)}</span><small>${x.total}</small></button>`,
    )
    .join("");
  $("nav").innerHTML =
    ["timeline", "explore", "star", "family"].map(nav).join("") +
    `<div class="navlabel">${qText("资料库")}</div>` +
    ["all", "recent", "sealed", "trash"].map(nav).join("") +
    `<div class="navlabel split">${qText("我的相册 ")}${btn("newAlbum", "Plus", "", "", "", qText("新建相册"))}</div>` +
    nav("albums") +
    albums;
  $("#space").innerHTML =
    (me.admin ? nav("ops") : "") +
    `<button class="disk" data-act="nav" data-id="vault"><span class="split">${icon("HardDrive", 16)}<span class="grow">${qText("存储空间")}</span>${icon("ChevronRight", 15)}</span><progress max="${me.total || 1}" value="${me.total - me.free}"></progress><small>${qText("可用 ")}${bytes(me.free)} / ${bytes(me.total)}</small></button>`;
  $("#dock").innerHTML =
    `<div>${["timeline", "explore", "vault"].map((k) => btn("nav", views[k][0], views[k][1], k, mode === k || (k === "vault" && !["timeline", "explore", "search"].includes(mode)) ? "active" : "")).join("")}</div>${btn("find", "Search", "", "", "", qText("搜索"))}`;
  syncStatus();
}
async function start() {
  try {
    me = await api("me");
    $("#login").hidden = true;
    $("#home").hidden = false;
    await render();
  } catch (e) {
    if (!me) {
      $("#login").hidden = false;
      $("#home").hidden = true;
      if (e.message !== qText("请重新登录")) signInError(e);
    } else fail(e);
  }
}
function clearSelection() {
  chosen.clear();
  selecting = false;
  $("#mass").hidden = true;
  $("#mass").replaceChildren();
  document.body.classList.remove("picking");
}
async function navigate(m = "timeline", p = "", q = "") {
  clearTimeout(timer);
  clearInterval(stream);
  clearSelection();
  dialog.close();
  mode = m;
  jumpIndex = null;
  parent = p;
  query = q;
  filter = "";
  memory = "";
  focusPoint = null;
  page = 0;
  sort = "date";
  paused = false;
  $("#search").value = q;
  document.body.classList.remove("open");
  await render(true);
}
// Keep one set of controls when rotating or resizing the browser.
const compact = matchMedia("(max-width: 700px)");
function positionSwitcher() {
  const quick = $("#quick"),
    current = document.body.dataset.page;
  if (!compact.matches) {
    if (quick.childElementCount)
      $(current === "timeline" ? "#filters" : "#actions").append(
        ...quick.children,
      );
    return;
  }
  if (current === "timeline") quick.append(...$("#filters").children);
  if (current === "explore") quick.append(...$("#actions").children);
}
compact.addEventListener("change", positionSwitcher);
function title(t, sub, actions = "") {
  $("#title").textContent = t;
  $("#count").textContent = sub;
  $("#actions").innerHTML = actions;
  document.title = t + qText(" · 栖云");
}
function dayName(key) {
  const x = new Date(key + "T12:00:00"),
    n = new Date();
  if (key === day(Date.now() / 1000)) return qText("今天");
  n.setDate(n.getDate() - 1);
  if (key === day(+n / 1000)) return qText("昨天");
  return x.toLocaleDateString(qLocale, {
    year: "numeric",
    month: "long",
    day: "numeric",
  });
}
function card(f, photo = false) {
  const k = f.kind,
    t = f.trash,
    id = f.id,
    media = ["image", "video"].includes(k) && !t;
  const art = icon(
    {
      folder: "Folder",
      audio: "Headphones",
      video: "Film",
      image: "Image",
      sealed: "LockKeyhole",
      doc: "FileText",
    }[k] || "File",
    36,
  );
  const picture =
    k === "image"
      ? thumb(id)
      : `<video muted playsinline preload="none" data-cover="/thumb/${id}" src="/file/${id}#t=0.1"></video><span class="play">--:--</span>`;
  const can = f.mine && !t && k !== "folder";
  const flags =
    (f.star ? `<i class="star">${icon("Heart", 15)}</i>` : "") +
    (f.shared ? icon("Users", 15) : "");
  return `<article data-id="${id}" class="item ${photo ? "photo" : ""} ${chosen.has(id) ? "chosen" : ""}"><button title="${esc(f.name)}" class="art ${k}" data-act="open" aria-label="${qText("打开 ")}${esc(f.name)}">${art}${media ? picture : ""}</button>
 ${photo ? "" : `<button class="meta" data-act="open"><strong class="ellipsis">${esc(f.name)}</strong><small>${esc(mode === "family" ? f.owner : day(t || f.created))} · ${k === "folder" ? qText("文件夹") : bytes(f.size)}</small></button><span class="when">${stamp(t || f.created)}</span><span class="size">${k === "folder" ? "—" : bytes(f.size)}</span>`}
 <div class="flags">${flags}</div>
 ${can ? btn("select", "Check", "", "", "tick", qText("选择 ") + f.name) : ""}${btn("more", "Ellipsis", "", "", "more", f.name + qText(" 的操作"))}</article>`;
}
const empty = (t, p = "", extra = "") =>
  `<div class="empty"><div class="stack"><i></i><i></i><i>${icon("Aperture", 33)}</i></div><h2>${esc(t)}</h2><p>${esc(p)}</p>${extra}</div>`;
const layouts = () =>
  `<div class="segments">${[
    ["flow", "Columns3", qText("瀑布流")],
    ["grid", "Grid2X2", qText("网格")],
    ["tight", "Grid3X3", qText("紧凑")],
    ["list", "List", qText("列表")],
  ]
    .map(([id, i, t]) =>
      btn("layout", i, "", id, layout === id ? "active" : "", t),
    )
    .join("")}</div>`;
function paintItems(list = items, photos = false) {
  if (!list.length) {
    const [text, desc, extra] = {
      timeline: [
        qText("时光从这里开始"),
        qText("拖入照片和视频，或从手机备份你的第一段回忆。"),
        btn("upload", "ImagePlus", qText("上传照片"), "", "primary"),
      ],
      all: [
        qText("文件夹还是空的"),
        qText("可直接拖入文件，或新建文件夹。"),
        btn("upload", "Upload", qText("上传文件"), "", "primary"),
      ],
      family: [
        qText("还没有共享内容"),
        qText("在文件菜单中选择「分享给家人」。"),
      ],
      trash: [
        qText("回收站是空的"),
        qText("移入回收站的文件会保留至手动删除。"),
      ],
      album: [
        qText("相册里还没有内容"),
        qText("在时光中多选照片添加，或直接上传到本相册。"),
        btn("nav", "Aperture", qText("前往时光"), "timeline", "line"),
      ],
      star: [qText("暂无收藏"), qText("在预览时点爱心即可收藏。")],
      sealed: [
        qText("创建你的第一个密封包"),
        qText("使用独立口令在浏览器本地加密文件。"),
        btn("private", "Lock", qText("加密上传"), "", "primary"),
      ],
    }[mode] || [qText("没有匹配的内容"), qText("换个关键词或筛选条件试试。")];
    files.innerHTML = empty(text, desc, extra);
    return;
  }
  const style = photos ? layout : mode === "all" ? fileLayout : "list";
  if (mode === "semantic" && photos) {
    files.innerHTML =
      '<div class="gallery grid">' +
      list.map((f) => card(f, true)).join("") +
      "</div>";
    observe();
    return;
  }
  if (photos && style !== "list") {
    files.innerHTML = group(list, (f) => day(f.shot))
      .map(
        ([d, arr]) =>
          `<section class="day" data-day="${d}"><div class="dateRow"><b>${dayName(d)}</b><small>${new Date(d + "T12:00:00").toLocaleDateString(qLocale, { weekday: "long" })} · ${qCount(arr.length, " 项")}</small>${btn("selectDay", "CheckSquare", "", d, "", qText("选择当天"))}</div><div class="gallery ${style}">${arr.map((f) => card(f, true)).join("")}</div></section>`,
      )
      .join("");
  } else {
    files.innerHTML = `<div class="docs ${style}">${style === "list" ? `<div class="listHead"><span>${qText("名称")}</span><span>${qText("时间")}</span><span>${qText("大小")}</span></div>` : ""}${list.map((f) => card(f)).join("")}</div>`;
  }
  observe();
}
// Keep the card under the fingers in view when switching photo layouts.
let pinch;
function distance(touches) {
  const [a, b] = touches;
  return Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY);
}
files.addEventListener(
  "touchstart",
  (e) => {
    pinch = null;
    if (
      e.touches.length !== 2 ||
      !e.target.closest(".day .gallery") ||
      !$("#actions [data-act=layout]")
    )
      return;
    pinch = { gap: distance(e.touches), anchor: e.target.closest(".item") };
  },
  { passive: true },
);
files.addEventListener(
  "touchmove",
  (e) => {
    if (!pinch || e.touches.length !== 2) return;
    if (e.cancelable) e.preventDefault();
    const ratio = distance(e.touches) / pinch.gap;
    if (ratio > 0.76 && ratio < 1.32) return;
    const views = ["flow", "grid", "tight"];
    const next = views[views.indexOf(layout) + (ratio < 1 ? 1 : -1)];
    const anchor = pinch.anchor;
    pinch = null;
    if (!next) return;
    const y = anchor?.getBoundingClientRect().top;
    document
      .querySelectorAll(".day .gallery")
      .forEach((el) => el.classList.replace(layout, next));
    layout = localStorage.qyView = next;
    document
      .querySelectorAll("#actions [data-act=layout]")
      .forEach((el) => el.classList.toggle("active", el.dataset.id === next));
    if (anchor) window.scrollBy(0, anchor.getBoundingClientRect().top - y);
  },
  { passive: false },
);
function observe() {
  observer?.disconnect();
  observer = new IntersectionObserver((entries) => {
    for (const e of entries)
      if (e.isIntersecting) {
        const video = e.target;
        // Probe the small cover first. Only seek the original on a cache miss.
        const poster = new Image();
        poster.onload = () => {
          if (video.isConnected) video.poster = poster.src;
        };
        poster.onerror = () => {
          if (!video.isConnected) return;
          const repair = () => {
            const row = items.find(
              (f) => f.id === video.closest("[data-id]")?.dataset.id,
            );
            if (row?.mine && me?.thumbnails?.v === 1 && me.thumbnails.video)
              sendCovers(
                [{ id: row.id, hash: row.hash, source: video }],
                tasks,
              );
          };
          if (video.readyState >= 2) repair();
          else video.addEventListener("loadeddata", repair, { once: true });
          if (video.readyState >= 1 && video.readyState < 2)
            video.currentTime = 0.1;
        };
        poster.src = video.dataset.cover;
        video.preload = "metadata";
        observer.unobserve(e.target);
      }
  });
  files.querySelectorAll("video").forEach((v) => {
    v.addEventListener(
      "loadedmetadata",
      () => {
        if (!Number.isFinite(v.duration)) return;
        const s = Math.floor(v.duration);
        const parts = [Math.floor(s / 60) % 60, s % 60];
        if (s >= 3600) parts.unshift(Math.floor(s / 3600));
        v.nextElementSibling.textContent = parts
          .map((x) => String(x).padStart(2, "0"))
          .join(":");
      },
      { once: true },
    );
    observer.observe(v);
  });
}
// Allow vertical scrolling and pinch gestures to cancel a pending long press.
let hold, consumed;
function cancelHold() {
  clearTimeout(hold?.timer);
  hold = null;
}
files.addEventListener("pointerdown", (e) => {
  cancelHold();
  consumed = null;
  if (!e.isPrimary || e.button !== 0) return;
  const card = e.target.closest(".item");
  if (!card || !e.target.closest(".art, .meta")) return;
  const file = selectable().find((f) => f.id === card.dataset.id);
  if (!file) return;
  hold = {
    x: e.clientX,
    y: e.clientY,
    timer: setTimeout(() => {
      if (!card.isConnected) return;
      consumed = card;
      toggle(file);
      navigator.vibrate?.(12);
      cancelHold();
    }, 470),
  };
});
files.addEventListener("pointermove", (e) => {
  if (hold && Math.hypot(hold.x - e.clientX, hold.y - e.clientY) > 9)
    cancelHold();
});
for (const name of ["pointerup", "pointercancel", "pointerleave", "dragstart"])
  files.addEventListener(name, cancelHold);
window.addEventListener("blur", cancelHold);
files.addEventListener("contextmenu", (e) => {
  if (
    (e.pointerType === "touch" || hold || consumed) &&
    e.target.closest(".item .art")
  )
    e.preventDefault();
});
files.addEventListener(
  "click",
  (e) => {
    if (consumed && consumed.contains(e.target) && e.detail) {
      e.preventDefault();
      e.stopImmediatePropagation();
      consumed = null;
    }
  },
  true,
);
function selectable() {
  return items.filter((x) => x.mine && !x.trash && x.kind !== "folder");
}
function selectbar() {
  document.body.classList.toggle("picking", selecting);
  const bar = $("#mass");
  bar.hidden = !selecting;
  document
    .querySelectorAll(".item")
    .forEach((el) => el.classList.toggle("chosen", chosen.has(el.dataset.id)));
  if (!selecting) {
    bar.replaceChildren();
    return;
  }
  const batch = items.filter((f) => chosen.has(f.id));
  const liked = batch.length > 0 && batch.every((f) => f.star);
  const action = (key, iconName, caption, title = caption, style = "") =>
    btn(key, iconName, "", "", style, title, caption);
  const size = batch.reduce((n, f) => n + f.size, 0);
  bar.innerHTML =
    btn(
      "selectAll",
      "CheckSquare",
      chosen.size === selectable().length ? qText("取消全选") : qText("全选"),
    ) +
    `<span>${qText("已选 ")}${qCount(chosen.size, " 项 · ")}${bytes(size)}</span>` +
    (batch.length
      ? action(
          "export",
          "Download",
          qText("下载"),
          batch.length === 1
            ? qText("下载原件")
            : size > MAX
              ? qText("逐个下载原件")
              : qText("下载 ZIP"),
        ) +
        action(
          "batchStar",
          "Heart",
          liked ? qText("取消收藏") : qText("收藏"),
          undefined,
          liked ? "liked" : "",
        ) +
        action(
          "batchAlbum",
          mode === "album" ? "Folder" : "FolderPlus",
          mode === "album" ? qText("移出相册") : qText("加入相册"),
        ) +
        action("makeLink", "Link2", qText("外链"), qText("加密外链")) +
        action(
          "batchTrash",
          "Trash2",
          qText("删除"),
          qText("移入回收站"),
          "danger",
        )
      : "") +
    btn("selectMode", "X", "", "", "", qText("完成选择"));
}
function toggle(f) {
  if (!selectable().includes(f)) return;
  selecting = true;
  if (chosen.has(f.id)) chosen.delete(f.id);
  else chosen.add(f.id);
  selectbar();
}
function pager(total) {
  $("#pages").innerHTML =
    total <= 200
      ? ""
      : `${page ? btn("prev", "ChevronLeft", qText("上一页")) : ""} ${page + 1} / ${Math.ceil(total / 200)} ${(page + 1) * 200 < total ? btn("next", "ChevronRight", qText("下一页")) : ""}`;
}
const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)");
let pageMotion, lastView;
function enterView(resetScroll) {
  const key = JSON.stringify([
    mode,
    parent,
    page,
    filter,
    mode === "explore" ? [exploreTab, memory] : mode === "ops" ? panel : null,
  ]);
  if (resetScroll) scrollTo(0, 0);
  if (key === lastView) return;
  const initial = !lastView;
  lastView = key;
  pageMotion?.cancel();
  if (
    initial ||
    reducedMotion.matches ||
    dialog.open ||
    document.activeElement?.matches(":focus-visible")
  )
    return;
  // Keep the navigation and fixed toolbars stationary, even on narrow screens.
  pageMotion = $(".wrap").animate(
    [
      { opacity: 0.45, transform: "translateY(9px)" },
      { opacity: 1, transform: "none" },
    ],
    { duration: 210, easing: "cubic-bezier(.22,1,.36,1)" },
  );
}
let flow,
  rail,
  jumpIndex = null;
const localDateArgs = () => ({
  utcMinutes: -new Date().getTimezoneOffset(),
  today: day(Date.now() / 1000),
});
async function allMedia(options) {
  const mark = seq;
  const first = await api("list", options);
  const seen = new Set(first.items.map((f) => f.id));
  while (mark === seq && first.items.length < first.total) {
    const part = await api("list", { ...options, skip: first.items.length });
    if (
      !part.items.length ||
      part.total !== first.total ||
      part.items.some((f) => seen.has(f.id))
    )
      throw Error(qText("图库已变化，请刷新"));
    for (const f of part.items) {
      seen.add(f.id);
      first.items.push(f);
    }
  }
  return first;
}
async function viewData(m, p, photos) {
  if (m === "ops") return paused && opsData ? opsData : api("ops");
  if (m === "albums" || m === "vault") return null;
  const explore = m === "explore";
  const args = {
    mode: explore ? "image" : filter || m,
    parent: p,
    search: query,
    skip: page * 200,
    sort: photos || explore ? "shot" : sort,
    ...localDateArgs(),
  };
  if (explore) {
    if (exploreTab === "map")
      return allMedia({ ...args, mode: "located", skip: 0 });
    if (!memory) return api("calendar", args);
    args.period = memory;
  }
  if (photos || explore) {
    const [data, calendar] = await Promise.all([
      api("list", args),
      explore || ["semantic", "ocr", "person", "best", "category"].includes(m)
        ? null
        : api("calendar", args),
    ]);
    return { ...data, calendar, args };
  }
  return api("list", args);
}
function resetFlow() {
  if (flow) flow.observer?.disconnect();
  flow = null;
  rail?.remove();
  rail = null;
}
function openFlow(data) {
  resetFlow();
  const state = (flow = {
    token: seq,
    args: data.args,
    start: data.args.skip,
    total: data.total,
    months: data.calendar?.months || [],
  });
  const target = jumpIndex;
  jumpIndex = null;
  if (state.months.length > 1) {
    rail = document.createElement("div");
    rail.className = "timeRail";
    rail.innerHTML =
      `<output></output><input aria-label="${qText("按年月定位")}" type="range" min="0" step="1" max="` +
      (state.months.length - 1) +
      '">';
    document.body.append(rail);
    const range = rail.querySelector("input");
    const label = rail.querySelector("output");
    const show = () => {
      const k = state.months[+range.value].key;
      label.textContent = qEnglish
        ? qMonth(k, true)
        : k.slice(0, 4) + qText(" 年 ") + +k.slice(-2) + qText(" 月");
      range.setAttribute("aria-valuetext", label.textContent);
    };
    state.at = () => {
      if (!rail || state.dragging) return;
      const top = files.querySelectorAll(".day");
      let key;
      for (const row of top)
        if (row.getBoundingClientRect().bottom > 100) {
          key = row.dataset.day.slice(0, 7);
          break;
        }
      const i = key
        ? state.months.findIndex((a) => a.key === key)
        : state.months.findLastIndex((a) => a.offset <= state.start);
      range.value = Math.max(0, i);
      show();
    };
    range.oninput = () => {
      state.dragging = true;
      show();
    };
    range.onpointerdown = () => (state.dragging = true);
    range.onpointerup =
      range.onpointercancel =
      range.onblur =
        () => (state.dragging = false);
    range.onchange = () => {
      state.dragging = false;
      const index = state.months[+range.value].offset;
      if (index >= state.start && index < state.start + items.length) {
        seekPhoto(index - state.start);
        return;
      }
      clearSelection();
      jumpIndex = index;
      page = Math.floor(index / 200);
      render(true).catch(fail);
    };
    state.at();
  }
  if (target !== null)
    requestAnimationFrame(() => {
      if (flow === state) seekPhoto(target - state.start);
    });
  watchEdges(state);
}
function seekPhoto(i) {
  const node = files.querySelectorAll(".item")[i];
  if (!node) return;
  const y = (node.closest(".day") || node).getBoundingClientRect().top;
  scrollBy(0, y - 90);
}
let scrollFrame = 0;
addEventListener(
  "scroll",
  () => {
    if (scrollFrame || !flow) return;
    scrollFrame = requestAnimationFrame(() => {
      scrollFrame = 0;
      flow?.at?.();
    });
  },
  { passive: true },
);
function watchEdges(s) {
  s.observer?.disconnect();
  const bottom = $("#pages");
  bottom.replaceChildren();
  s.observer = new IntersectionObserver(
    (entries) => {
      for (const e of entries)
        if (e.isIntersecting && flow === s && !dialog.open) {
          extendFlow(e.target === bottom ? 1 : -1).catch(fail);
        }
    },
    { rootMargin: "550px 0px" },
  );
  if (s.start + items.length < s.total) {
    bottom.innerHTML = `<button class="line">${qText("继续加载")}</button>`;
    bottom.firstChild.onclick = () => extendFlow(1).catch(fail);
    s.observer.observe(bottom);
  }
  if (s.start && files.firstElementChild)
    s.observer.observe(files.firstElementChild);
}
async function extendFlow(step) {
  const s = flow;
  if (!s || s.token !== seq) return;
  if (s.pending) {
    await s.pending;
    if (s === flow && s.direction !== step) return extendFlow(step);
    return;
  }
  const skip = step > 0 ? s.start + items.length : s.start - 200;
  if (skip < 0 || skip >= s.total) return;
  s.direction = step;
  s.pending = (async () => {
    const data = await api("list", { ...s.args, skip });
    if (flow !== s || s.token !== seq) return;
    const ids = new Set(items.map((f) => f.id));
    if (
      data.total !== s.total ||
      !data.items.length ||
      data.items.some((f) => ids.has(f.id))
    )
      throw Error(qText("图库已变化，请刷新时光"));
    const anchor = Array.from(files.querySelectorAll(".item")).find(
      (el) => el.getBoundingClientRect().bottom > 100,
    );
    const before = anchor?.getBoundingClientRect().top;
    if (step < 0) {
      items = data.items.concat(items);
      s.start = skip;
    } else items.push(...data.items);
    // Keep a window around the viewport. Avoid evicting active selections or an open viewer.
    if (items.length > 800 && !selecting && !dialog.open) {
      if (step > 0) {
        items.splice(0, 200);
        s.start += 200;
      } else items.splice(-200);
    }
    paintItems(items, true);
    if (anchor) {
      const node = files.querySelector('[data-id="' + anchor.dataset.id + '"]');
      if (node) scrollBy(0, node.getBoundingClientRect().top - before);
    }
    if (selecting) selectbar();
    watchEdges(s);
  })();
  try {
    await s.pending;
  } finally {
    s.pending = null;
  }
}
function prefetchPhoto(f) {
  if (!flow) return;
  const i = items.indexOf(f);
  if (i >= items.length - 8 && flow.start + items.length < flow.total)
    extendFlow(1).catch(fail);
  if (i < 8 && flow.start > 0) extendFlow(-1).catch(fail);
}
async function render(resetScroll = false) {
  if (!me) return;
  const token = ++seq,
    m = mode,
    p = parent;
  const photos = [
    "timeline",
    "image",
    "video",
    "person",
    "ocr",
    "semantic",
    "best",
    "category",
  ].includes(m);
  clearInterval(stream);
  resetFlow();
  // Commit title, controls and content together. A slow previous page must never paint.
  const [profile, overview, data] = await Promise.all([
    api("me"),
    api("summary"),
    viewData(m, p, photos),
  ]);
  if (token !== seq) return;
  if (data?.items && !data.items.length && page && m !== "explore") {
    page--;
    return render(resetScroll);
  }
  me = profile;
  summary = overview;
  chromeUI();
  $("#pages").replaceChildren();
  $("#crumb").replaceChildren();
  document.body.dataset.page = mode;
  $("#quick").replaceChildren();
  $("#filters").replaceChildren();
  files.className = "";
  document.body.classList.toggle("ops", mode === "ops");
  if (mode === "ops") dashboard(token, data);
  else if (mode === "albums") albumsView();
  else if (mode === "vault") vaultView();
  else if (mode === "explore") {
    explore(data);
    if (exploreTab === "memories" && !memory) smartEntry();
  } else renderList(data, m, p, photos);
  enterView(resetScroll);
}
function renderList(data, m, p, photos) {
  items = data.items;
  const album = summary.albums.find((a) => a.id === p);
  const count = qCount(data.total, " 项");
  let controls = photos
    ? layouts()
    : `<select id="sort" aria-label="${qText("排序")}">${opt({ date: qText("最新优先"), name: qText("名称"), size: qText("大小"), shot: qText("拍摄时间") }, sort)}</select>`;
  if (m === "all") {
    controls =
      btn("mkdir", "FolderPlus", "", "", "line", qText("新建文件夹")) +
      btn(
        "view",
        fileLayout === "list" ? "Grid2X2" : "List",
        "",
        "",
        "line",
        qText("切换视图"),
      ) +
      controls;
    $("#crumb").innerHTML = [{ id: "", name: qText("所有文件") }, ...data.path]
      .map((f) => btn("folder", "", f.name, f.id))
      .join(icon("ChevronRight", 14));
  }
  if (m === "album" && album) {
    $("#crumb").innerHTML = btn(
      "nav",
      "ChevronLeft",
      qText("全部相册"),
      "albums",
    );
    controls =
      btn(
        "familyPanel",
        "Users",
        qText("共享"),
        "",
        "line",
        qText("成员、留言与链接"),
      ) +
      (album.role === "owner"
        ? btn("renameAlbum", "Pencil", "", "", "", qText("相册改名")) +
          btn("deleteAlbum", "Trash2", "", "", "", qText("删除相册"))
        : "") +
      controls;
  }
  if (["best", "category"].includes(m))
    $("#crumb").innerHTML =
      btn("curate", "ChevronLeft", qText("智能整理")) + esc(qText(p));
  if (["person", "ocr", "semantic"].includes(m))
    $("#crumb").innerHTML =
      btn("smart", "ChevronLeft", qText("智能搜索")) +
      (m === "person" ? "" : esc(p));
  if (selectable().length)
    controls += btn("selectMode", "", qText("选择"), "", "line");
  if (m === "sealed")
    controls = btn("private", "Lock", qText("加密上传"), "", "primary");
  const info = {
    timeline: count + qText(" · 按拍摄时间排列"),
    trash: count + qText(" · 手动清理，永久删除不可撤销"),
    family: count + qText(" · 家人共享的文件"),
    search: count + " · " + query,
    sealed: qText("在浏览器内加密和解锁 · 口令无法找回"),
  };
  title(
    m === "album" ? album?.name || qText("相册") : views[m][1],
    info[m] || count,
    controls,
  );
  if (["timeline", "all"].includes(m))
    $("#filters").innerHTML = (
      m === "timeline"
        ? ["", "image", "video"]
        : ["", "image", "video", "audio", "doc"]
    )
      .map((k) =>
        btn(
          "filter",
          "",
          k ? views[k][1] : qText("全部"),
          k,
          k === filter ? "active" : "",
        ),
      )
      .join("");
  if (m === "sealed")
    $("#filters").innerHTML =
      btn("links", "Link2", qText("外链管理 · ") + summary.links.length) +
      btn("privateInfo", "Info", qText("使用说明"));
  if (m === "timeline") positionSwitcher();
  paintItems(items, photos);
  if (photos) openFlow(data);
  else pager(data.total);
  chosen = new Set([...chosen].filter((id) => items.some((f) => f.id === id)));
  selectbar();
}
function signInError(error) {
  const unreachable = error instanceof TypeError || !navigator.onLine;
  $(".login-server").classList.toggle("offline", unreachable);
  $("#loginError").textContent = unreachable
    ? qText("无法连接栖云，请检查网络和服务器地址")
    : error.message;
}
function revealPassword(visible) {
  const button = $('#signin [data-act="showpass"]');
  $("#signin [name=password]").type = visible ? "text" : "password";
  button.setAttribute(
    "aria-label",
    visible ? qText("隐藏密码") : qText("显示密码"),
  );
  button.innerHTML = icon(visible ? "EyeOff" : "Eye");
}
async function copyServer() {
  try {
    if (navigator.clipboard) {
      await navigator.clipboard.writeText(location.origin);
    } else {
      // LAN HTTP has no Clipboard API. Select just the public server address.
      const text = document.createElement("textarea");
      text.value = location.origin;
      text.readOnly = true;
      text.style.position = "fixed";
      text.style.opacity = "0";
      const previous = document.activeElement;
      document.body.append(text);
      try {
        text.select();
        if (!document.execCommand("copy")) throw Error();
      } finally {
        text.remove();
        previous?.focus({ preventScroll: true });
      }
    }
    toast(qText("已复制服务器地址"));
  } catch {
    toast(qText("无法自动复制，请手动复制 ") + location.origin);
  }
}
$("#signin").onsubmit = async (e) => {
  e.preventDefault();
  const b = $("#signin [type=submit]");
  if (b.disabled) return;
  b.disabled = true;
  b.textContent = qText("正在登录…");
  $("#loginError").textContent = "";
  try {
    const result = await api(
      "login",
      Object.fromEntries(new FormData(e.target)),
    );
    e.target.reset();
    revealPassword(false);
    await start();
    if (result.setup && me?.admin && !localOnly()) await showPair();
  } catch (err) {
    signInError(err);
  } finally {
    b.disabled = false;
    b.textContent = qText("登录");
  }
};

function albumsView() {
  title(
    qText("我的相册"),
    qEnglish
      ? summary.albums.length +
          (summary.albums.length === 1 ? " album" : " albums")
      : summary.albums.length + qText(" 本相册"),
    btn("newAlbum", "Plus", qText("新建相册"), "", "primary"),
  );
  files.innerHTML = summary.albums.length
    ? `<div class="books">${summary.albums.map((a) => `<button data-act="album" data-id="${a.id}"><div>${a.cover ? thumb(a.cover) : icon("Album", 35)}</div><strong class="ellipsis">${esc(a.name)}</strong><small>${esc(albumCaption(a))}</small></button>`).join("")}</div>`
    : empty(
        qText("把回忆收进相册"),
        qText("一张照片可以属于多个相册，不会重复占用空间。"),
        btn("newAlbum", "Plus", qText("新建相册"), "", "line"),
      );
}
function vaultView() {
  title(
    qText("保险库"),
    me.name +
      (me.profile === "router"
        ? qText(" · 路由器轻量模式")
        : qText(" · 个人空间")),
    btn("settings", "Settings", qText("账号设置"), "", "line"),
  );
  const last = summary.backup
    ? qText("最近收到手机原件 · ") + stamp(summary.backup)
    : qText("尚未收到手机备份");
  files.innerHTML = `<div class="inset vaultStats"><div class="split"><h2>${bytes(me.used)}</h2>${badge(me.profile === "router" ? qText("路由器轻量模式") : qText("个人占用"))}</div><progress max="${me.total || 1}" value="${me.total - me.free}"></progress><p>${qText("主磁盘可用 ")}${bytes(me.free)} / ${bytes(me.total)}</p></div><div class="vaultGrid">${["albums", "star", "all", "family", "sealed", "trash"].map((k) => nav(k)).join("")}</div>
 <div class="inset">${row("backup", "Smartphone", qText("手机备份"))}<p>${last}</p><hr>${row("queue", "CloudUpload", qText("传输任务"))}${row("links", "Link2", qText("管理加密外链"))}${me.admin ? nav("ops") : ""}${row("logout", "Lock", qText("锁定并退出"))}</div>`;
}
let exploreTab = "memories";
function explore(data) {
  const geo = exploreTab === "map";
  title(
    qText("探索"),
    geo
      ? qText("只在本机绘制足迹，不向地图服务发送坐标")
      : qText("重新发现你的照片"),
    `<div class="segments">${btn("exploreTab", "GalleryHorizontalEnd", qText("回忆"), "memories", geo ? "" : "active")}${btn("exploreTab", "Map", qText("足迹"), "map", geo ? "active" : "")}</div>`,
  );
  positionSwitcher();
  items = data.items || [];
  if (!geo) {
    if (memory) {
      $("#filters").innerHTML =
        btn("month", "ChevronLeft", qText("返回精选")) +
        "<b>" +
        esc(memory === "today" ? qText("那年今日") : memory) +
        "</b>";
      paintItems(items, true);
      return openFlow(data);
    }
    const stories = [data.today, ...data.months].filter(Boolean);
    if (!stories.length) {
      files.innerHTML = empty(
        qText("还没有回忆"),
        qText("上传照片后，会按月份自动整理。"),
        btn("upload", "ImagePlus", qText("上传照片"), "", "primary"),
      );
      return;
    }
    files.innerHTML = `<div class="memories">${stories.map(({ key: k, id, count }) => `<button data-act="month" data-id="${esc(k)}">${thumb(id)}<div><small>${k === "today" ? qText("往年同日") : k.slice(0, 4) + (qEnglish ? "" : qText(" 年"))}　/　${qCount(count, " 张照片")}</small><h2>${k === "today" ? qText("那年今日") : qEnglish ? qMonth(k) : +k.slice(-2) + qText(" 月的光影")}</h2></div>${icon("ArrowUpRight", 22)}</button>`).join("")}</div>`;
    return;
  }
  const points = group(
    items,
    (f) => f.meta.lat.toFixed(1) + "," + f.meta.lon.toFixed(1),
  );
  files.innerHTML = `<div class="map"><div id="plane"><svg viewBox="0 0 3600 1800" preserveAspectRatio="none"><path fill-rule="evenodd" d="${worldPath}"/></svg>${points.map(([k, arr], i) => `<button class="pin" style="left:${(180 + arr[0].meta.lon) / 3.6}%;top:${(90 - arr[0].meta.lat) / 1.8}%" data-act="pin" data-id="${i}" title="${k}">${thumb(arr[0].id)}<b>${arr.length}</b></button>`).join("")}</div><div class="mapButtons">${btn("mapIn", "ZoomIn", "", "", "", qText("放大"))}${btn("mapOut", "ZoomOut", "", "", "", qText("缩小"))}${btn("mapReset", "RefreshCw", "", "", "", qText("复位"))}</div></div><div id="places"></div><div id="atPlace"></div>`;
  $("#places").innerHTML = points.length
    ? points
        .map(([k, arr], i) =>
          btn("pin", "MapPin", k + " · " + arr.length, i, "line"),
        )
        .join("")
    : `<p>${qText("暂无定位照片。上传保留 EXIF 拍摄坐标的原图后，即可在这里查看。")}</p>`;
  const stage = $(".map"),
    plane = $("#plane");
  let z = 1,
    x = 0,
    y = 0,
    drag;
  function update() {
    const dx = (plane.clientWidth * z - stage.clientWidth) / 2,
      dy = (plane.clientHeight * z - stage.clientHeight) / 2;
    x = Math.min(dx, Math.max(-dx, x));
    y = Math.min(dy, Math.max(-dy, y));
    plane.style.transform = `translate(-50%,-50%) translate(${x}px,${y}px) scale(${z})`;
    plane.style.setProperty("--counter", 1 / z);
  }
  focusPoint = (key, i) => {
    if (key === "pin") {
      const [k, arr] = points[i];
      z = Math.max(3, z);
      x = (-arr[0].meta.lon / 360) * plane.clientWidth * z;
      y = (arr[0].meta.lat / 180) * plane.clientHeight * z;
      $("#atPlace").innerHTML =
        `<h2>${k} · ${qCount(arr.length, " 张照片")}</h2><div class="gallery grid">${arr.map((f) => card(f, true)).join("")}</div>`;
    } else if (key === "mapReset") {
      z = 1;
      x = 0;
      y = 0;
      $("#atPlace").replaceChildren();
    } else {
      let before = z;
      z = Math.max(1, Math.min(32, z * (key === "mapIn" ? 1.6 : 0.625)));
      x *= z / before;
      y *= z / before;
    }
    update();
  };
  stage.onpointerdown = (e) => {
    if (e.target.closest("button")) return;
    drag = [e.clientX - x, e.clientY - y];
    stage.setPointerCapture(e.pointerId);
  };
  stage.onpointermove = (e) => {
    if (!drag) return;
    x = e.clientX - drag[0];
    y = e.clientY - drag[1];
    update();
  };
  stage.onlostpointercapture = () => (drag = null);
  stage.onwheel = (e) => {
    e.preventDefault();
    focusPoint(e.deltaY < 0 ? "mapIn" : "mapOut");
  };
  update();
}
async function curate(skip = 0) {
  const [s, data] = await Promise.all([
    api("visionStatus"),
    api("curation", { skip }),
  ]);
  if (!s.enabled) return smartHome(s);
  const groups = data.groups
    .map(
      (g) =>
        `<button class="pairRow" data-compare="${g.id}"><span>${thumb(g.id)}${thumb(g.second)}</span><span>${g.exact ? qText("相同内容") : qText("相似画面")} · ${qCount(g.total, " 张")}<small>${qText("可核对 ")}${bytes(g.bytes)}</small></span>${icon("ChevronRight")}</button>`,
    )
    .join("");
  modal(
    qText("智能整理"),
    `<div class="curation"><button class="line" id="dailyBest">${icon("Heart")}${qText(" 每日优选")}</button><p>${qText("每天推荐一张。优先保留收藏，综合比较清晰度、曝光和分辨率。")}</p>
 <div class="categoryGrid">${data.categories.map((c, i) => `<button data-category="${i}">${thumb(c.cover)}<span>${esc(qText(c.name))} · ${c.total}</span></button>`).join("")}</div>
 <h3>${qText("相似照片 · ")}${qCount(data.total, " 组")}</h3><p>${qText("逐组查看，不会自动清理。每次最多核对 200 张候选。")}</p>
 ${groups || `<small>${qText("暂时没有相似照片")}</small>`}
 <div class="foot">${skip ? `<button id="newerGroups">${qText("上一批")}</button>` : ""}${skip + 40 < data.total ? `<button id="olderGroups">${qText("下一批")}</button>` : ""}</div>
 </div>`,
  );
  $("#dailyBest").onclick = () => navigate("best").catch(fail);
  dialog
    .querySelectorAll("[data-category]")
    .forEach(
      (b) =>
        (b.onclick = () =>
          navigate("category", data.categories[+b.dataset.category].name).catch(
            fail,
          )),
    );
  dialog
    .querySelectorAll("[data-compare]")
    .forEach(
      (b) => (b.onclick = () => comparePhotos(b.dataset.compare).catch(fail)),
    );
  if ($("#newerGroups"))
    $("#newerGroups").onclick = () => curate(skip - 40).catch(fail);
  if ($("#olderGroups"))
    $("#olderGroups").onclick = () => curate(skip + 40).catch(fail);
}
async function comparePhotos(id) {
  const { items: rows } = await api("curation", { id });
  modal(
    qText("核对相似照片"),
    `<div class="curation"><p>${qText("点击图片放大。推荐保留项、收藏、共享或已入册的照片受保护。仅勾选项会移入云端回收站。")}</p>
 <div class="compareRows">${rows
   .map((f, i) => {
     const reason = !i
       ? qText("建议保留")
       : f.star
         ? qText("已收藏")
         : f.shared
           ? qText("共享或已入册")
           : "";
     return `<div><button data-enlarge="${i}">${thumb(f.id)}</button><small class="ellipsis">${esc(f.name)}</small><small>${bytes(f.size)} · ${Math.round(f.quality)}${qText(" 分")}</small>${reason ? `<b>${reason}</b>` : `<label><input type="checkbox" value="${i}">${qText("选择清理")}</label>`}</div>`;
   })
   .join(
     "",
   )}</div><div class="foot"><button data-act="curate">${qText("返回")}</button><button id="discardSet" disabled class="primary danger">${qText("移入回收站")}</button></div></div>`,
  );
  dialog
    .querySelectorAll("[data-enlarge]")
    .forEach(
      (b) => (b.onclick = () => b.parentElement.classList.toggle("large")),
    );
  const checked = () =>
    [...dialog.querySelectorAll(".compareRows input:checked")].map(
      (c) => rows[+c.value].id,
    );
  dialog
    .querySelectorAll(".compareRows input")
    .forEach(
      (c) =>
        (c.onchange = () => ($("#discardSet").disabled = !checked().length)),
    );
  $("#discardSet").onclick = async () => {
    const ids = checked();
    if (
      !ids.length ||
      !confirm(
        qText("将选中的 ") + qCount(ids.length, " 张照片移入云端回收站？"),
      )
    )
      return;
    try {
      await api("discardSimilar", { id, ids });
      await render();
      await curate();
    } catch (e) {
      fail(e);
    }
  };
}
async function storyShelf(anchor) {
  const { stories } = await api("stories", localDateArgs());
  for (const s of stories) s.name = qStory(s.name);
  if (!anchor.isConnected || !stories.length) return;
  const box = document.createElement("div");
  box.className = "storyShelf";
  box.innerHTML = stories
    .map(
      (s, i) =>
        `<button data-story="${i}" aria-label="${esc(s.name)}">${thumb(s.cover)}<span><small>${s.annual ? qCount(s.days, " 个记录日 · ") + qCount(s.photos, " 张照片") : qCount(s.slides, " 个片段")}</small><b>${esc(s.name)}</b></span>${icon("Play", 20)}</button>`,
    )
    .join("");
  box
    .querySelectorAll("[data-story]")
    .forEach(
      (b) =>
        (b.onclick = () => openStory(stories[+b.dataset.story]).catch(fail)),
    );
  anchor.after(box);
}
async function openStory(story) {
  const data = await api("list", {
    mode: "story",
    parent: story.id,
    ...localDateArgs(),
  });
  if (!data.items.length) return;
  modal(
    story.name,
    `<div class="storyStats">${[
      [story.days, qText("记录日")],
      [story.photos, qText("照片")],
      [story.videos, qText("视频")],
      [story.favorites, qText("收藏")],
      [story.places, qText("足迹")],
    ]
      .map(([n, k]) => `<span><b>${n}</b>${k}</span>`)
      .join("")}</div>
 <div class="projection"><img alt=""><b></b></div>
 <div class="storyKeys"><button id="prevSlide" aria-label="${qText("上一张")}">${icon("ChevronLeft")}</button><button id="autoSlide" class="line"></button><button id="nextSlide" aria-label="${qText("下一张")}">${icon("ChevronRight")}</button></div>`,
    "recap",
  );
  const box = $(".projection"),
    image = box.querySelector("img"),
    label = box.querySelector("b");
  let index = 0,
    timer,
    playing = data.items.length > 1;
  function show(i) {
    clearTimeout(timer);
    if (!box.isConnected || !dialog.open) return;
    index = (i + data.items.length) % data.items.length;
    const f = data.items[index];
    image.src = f.special ? "/media/" + f.id + "/display" : "/file/" + f.id;
    image.alt = f.name;
    label.textContent =
      day(f.shot) + "　" + (index + 1) + " / " + data.items.length;
    if (!reducedMotion.matches)
      image.animate([{ opacity: 0.25 }, { opacity: 1 }], { duration: 370 });
    $("#autoSlide").textContent = playing ? qText("暂停") : qText("播放");
    if (playing)
      timer = setTimeout(() => {
        if (index === data.items.length - 1) {
          playing = false;
          show(index);
        } else show(index + 1);
      }, 4200);
  }
  $("#prevSlide").onclick = () => show(index - 1);
  $("#nextSlide").onclick = () => show(index + 1);
  $("#autoSlide").onclick = () => {
    playing = !playing;
    show(playing && index === data.items.length - 1 ? 0 : index);
  };
  show(0);
}
function editPicture(f) {
  const presets = {
    natural: qText("原色"),
    warm: qText("暖阳"),
    cool: qText("清冽"),
    mono: qText("黑白"),
    fade: qText("柔雾"),
  };
  const ratios = {
    original: qText("原比例"),
    square: "1:1",
    portrait: "4:5",
    landscape: "4:3",
    wide: "16:9",
  };
  modal(
    qText("编辑照片"),
    `<div class="editStage"><canvas></canvas></div>
 <div class="editTools"><select id="cropRatio" aria-label="${qText("裁剪比例")}">${opt(ratios, "original")}</select><button id="rotatePhoto" class="line">${qText("旋转 90°")}</button><button id="resetPhoto">${qText("重置")}</button></div>
 <div class="looks">${Object.entries(presets)
   .map(([k, n]) => `<button data-look="${k}">${n}</button>`)
   .join("")}</div>
 ${[
   ["zoom", qText("裁剪缩放"), 100, 400, 100],
   ["x", qText("水平位置"), 0, 100, 50],
   ["y", qText("垂直位置"), 0, 100, 50],
   ["light", qText("亮度"), -60, 60, 0],
 ]
   .map(
     ([k, n, min, max, value]) =>
       `<label class="tune">${n}<input type="range" id="crop-${k}" min="${min}" max="${max}" value="${value}"></label>`,
   )
   .join("")}
 <small>${qText("在原目录保存静态 JPEG 副本，保留原图。")}</small>
 <div class="foot"><button id="exitEdit">${qText("取消")}</button><button class="primary" disabled id="saveEdit">${qText("另存副本")}</button></div>`,
    "editPhoto",
  );
  const stage = $(".editStage"),
    canvas = stage.querySelector("canvas"),
    ctx = canvas.getContext("2d", { willReadFrequently: true });
  const picture = new Image(),
    base = document.createElement("canvas");
  let turns = 0,
    preset = "natural",
    frame = 0;
  const options = () => ({
    id: f.id,
    ratio: $("#cropRatio").value,
    turns,
    preset,
    zoom: +$("#crop-zoom").value / 100,
    x: +$("#crop-x").value / 100,
    y: +$("#crop-y").value / 100,
    light: +$("#crop-light").value,
  });
  function draw() {
    if (!stage.isConnected || !base.width) return;
    const o = options(),
      width = base.width,
      height = base.height,
      w = turns % 2 ? height : width,
      h = turns % 2 ? width : height;
    const ratio =
      { square: 1, wide: 16 / 9, portrait: 0.8, landscape: 4 / 3 }[o.ratio] ||
      w / h;
    const cw = Math.max(1, Math.round(Math.min(w, h * ratio) / o.zoom)),
      ch = Math.max(1, Math.round(Math.min(h, w / ratio) / o.zoom));
    canvas.width = cw;
    canvas.height = ch;
    ctx.translate(w / 2 - (w - cw) * o.x, h / 2 - (h - ch) * o.y);
    ctx.rotate((turns * Math.PI) / 2);
    ctx.drawImage(base, -width / 2, -height / 2);
    const buffer = ctx.getImageData(0, 0, cw, ch),
      data = buffer.data;
    for (let i = 0; i < data.length; i += 4) {
      let r = data[i],
        g = data[i + 1],
        b = data[i + 2];
      if (preset === "warm") {
        r += 14;
        g += 4;
        b -= 12;
      }
      if (preset === "cool") {
        r -= 12;
        g += 3;
        b += 15;
      }
      if (preset === "mono") r = g = b = 0.299 * r + 0.587 * g + 0.114 * b;
      if (preset === "fade") {
        r = r * 0.82 + 25;
        g = g * 0.82 + 25;
        b = b * 0.82 + 25;
      }
      data[i] = r + o.light;
      data[i + 1] = g + o.light;
      data[i + 2] = b + o.light;
    }
    ctx.putImageData(buffer, 0, 0);
    $("#crop-x").disabled = cw === w;
    $("#crop-y").disabled = ch === h;
    dialog
      .querySelectorAll("[data-look]")
      .forEach((b) =>
        b.setAttribute("aria-pressed", b.dataset.look === preset),
      );
  }
  function refresh() {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(draw);
  }
  base.width = 0;
  picture.onload = () => {
    if (!stage.isConnected) return;
    const s = Math.min(
      1,
      1100 / Math.max(picture.naturalWidth, picture.naturalHeight),
    );
    base.width = Math.max(1, Math.round(picture.naturalWidth * s));
    base.height = Math.max(1, Math.round(picture.naturalHeight * s));
    base.getContext("2d").drawImage(picture, 0, 0, base.width, base.height);
    draw();
    $("#saveEdit").disabled = false;
  };
  picture.onerror = () => {
    if (stage.isConnected) fail(Error(qText("无法读取照片")));
  };
  picture.src = f.special ? "/media/" + f.id + "/display" : "/file/" + f.id;
  dialog.querySelectorAll("select,input").forEach((b) => (b.oninput = refresh));
  dialog.querySelectorAll("[data-look]").forEach(
    (b) =>
      (b.onclick = () => {
        preset = b.dataset.look;
        refresh();
      }),
  );
  $("#rotatePhoto").onclick = () => {
    turns = (turns + 1) % 4;
    refresh();
  };
  $("#resetPhoto").onclick = () => editPicture(f);
  $("#exitEdit").onclick = () => preview(f);
  $("#saveEdit").onclick = async (e) => {
    const b = e.currentTarget;
    b.disabled = true;
    try {
      const saved = await api("editPhoto", options());
      if (stage.isConnected) dialog.close();
      toast(qText("已保存 ") + saved.name);
      await render();
    } catch (error) {
      b.disabled = false;
      fail(error);
    }
  };
}
function smartEntry() {
  if (me.profile === "router") return;
  const strip = document.createElement("div");
  strip.className = "smartEntry";
  strip.innerHTML =
    btn("smart", "Search", qText("人物与智能搜索"), "", "line") +
    btn("curate", "Images", qText("智能整理"), "", "line");
  files.prepend(strip);
  storyShelf(strip).catch(fail);
}
async function smartHome(state) {
  const s = state || (await api("visionStatus"));
  const waiting = s.enabled && !s.error && (s.active || s.done < s.total);
  const status =
    qText(s.error) ||
    (s.enabled
      ? qText("已索引 ") +
        (s.done - s.failed) +
        " / " +
        qCount(s.total, " 张") +
        (s.failed ? " · " + qCount(s.failed, " 张失败") : "") +
        (waiting ? qText(" · 整理中") : "")
      : qText("本机分析 · 仅自己可见"));
  const cards = s.people
    .map(
      (p, i) =>
        `<button class="personCard" data-face="${i}"><span><img alt="" src="/thumb/${p.cover}"></span><b class="ellipsis">${esc(p.name || qText("人物 ") + (i + 1))}</b><small>${qCount(p.total, " 张")}</small></button>`,
    )
    .join("");
  const setup = s.available
    ? `<button class="primary" id="enableVision">${qText("开启本地索引")}</button>`
    : `<p>${qText("此服务器尚未安装模型。在部署目录运行 setup-tools.py --ai 并重启后即可使用。")}</p>`;
  modal(
    qText("人物与智能搜索"),
    `<div class="vision"><div class="split"><small id="visionState">${esc(status)}</small>${btn("smart", "RefreshCw", "", "", "", qText("刷新"))}</div>
 ${
   s.enabled
     ? `<input id="visualQuery" maxlength="100" placeholder="${qText("例如，雪山下的星空")}" aria-label="${qText("画面或照片内文字")}">
 <div class="visualModes"><button class="primary" data-visual="semantic">${qText("搜画面")}</button><button class="line" data-visual="ocr">${qText("搜照片文字")}</button></div>
 <small>${qText("画面按相似度排序，最多 100 张。文字按识别结果匹配。")}</small>
 <h3>${qText("人物")}</h3><div class="people">${cards || `<small>${qText("暂无人物分组")}</small>`}</div>
 <p>${qText("自动分组可能有误。点人物可浏览、命名或合并。")}</p>
 ${s.failed || s.error ? `<button id="enableVision" class="line">${qText("重试索引")}</button>` : ""}
 <button id="clearVision" class="danger">${qText("关闭并清除智能索引")}</button>`
     : `<p>${qText("仅处理你账号中的云端照片，包括今后上传的照片。服务器本地保存照片特征、人脸特征和识别文字，用于搜索与分组。可随时关闭并清除。")}</p>${setup}`
 }
 </div>`,
  );
  const box = $(".vision");
  if ($("#enableVision"))
    $("#enableVision").onclick = async (e) => {
      e.currentTarget.disabled = true;
      try {
        await smartHome(await api("visionStart"));
      } catch (error) {
        fail(error);
      }
    };
  if (!s.enabled) return;
  $("#clearVision").onclick = () =>
    form(
      qText("清除智能索引"),
      `<p>${qText("移除本账号的特征、人物命名和识别文字，保留原件。")}</p>`,
      () => api("visionClear"),
      qText("关闭并清除"),
      "danger",
    );
  box.querySelectorAll("[data-visual]").forEach(
    (b) =>
      (b.onclick = () => {
        const q = $("#visualQuery").value.trim();
        if (!q) return;
        navigate(b.dataset.visual, q).catch(fail);
      }),
  );
  $("#visualQuery").onkeydown = (e) => {
    if (e.key === "Enter") box.querySelector("[data-visual]").click();
  };
  box.querySelectorAll("[data-face]").forEach((b) => {
    const p = s.people[+b.dataset.face];
    const img = b.querySelector("img");
    const [x, y, w, h] = JSON.parse(p.rect);
    const fit = () => {
      const k = 0.57 / Math.max(w * img.naturalWidth, h * img.naturalHeight);
      if (!isFinite(k)) return;
      Object.assign(img.style, {
        width: k * img.naturalWidth * 100 + "%",
        height: k * img.naturalHeight * 100 + "%",
        left: (0.5 - (x + w / 2) * img.naturalWidth * k) * 100 + "%",
        top: (0.5 - (y + h / 2) * img.naturalHeight * k) * 100 + "%",
      });
    };
    img.onload = fit;
    if (img.complete) fit();
    b.onclick = () => {
      modal(
        p.name || qText("人物分组"),
        `<div class="vision"><button class="primary" id="faceOpen">${qText("查看 ")}${qCount(p.total, " 张照片")}</button><hr><label>${qText("人物名称")}<input id="faceName" maxlength="50" value="${esc(p.name)}" placeholder="${qText("留空可移除名称")}"></label><button id="nameFace" class="line">${qText("保存名称")}</button>
      ${s.people.length > 1 ? `<hr><label>${qText("合并至")}<select id="faceTo">${s.people.map((t, i) => (t.id === p.id ? "" : `<option value="${t.id}">${esc(t.name || qText("人物 ") + (i + 1))} · ${qCount(t.total, " 张")}</option>`)).join("")}</select></label><button class="line" id="mergeFace">${qText("合并分组")}</button>` : ""}</div>`,
      );
      $("#faceOpen").onclick = () => navigate("person", p.id).catch(fail);
      $("#nameFace").onclick = () =>
        api("personName", { id: p.id, name: $("#faceName").value })
          .then(smartHome)
          .catch(fail);
      if ($("#mergeFace"))
        $("#mergeFace").onclick = () => {
          if (confirm(qText("将两组照片合并到选中的人物？暂不支持撤销合并。")))
            api("personMerge", { id: p.id, to: $("#faceTo").value })
              .then(smartHome)
              .catch(fail);
        };
    };
  });
  if (waiting) {
    const tick = async () => {
      if (!box.isConnected || !dialog.open) return;
      try {
        const next = await api("visionStatus");
        if (!box.isConnected || !dialog.open) return;
        if ((!next.active && next.done === next.total) || next.error) {
          if (!$("#visualQuery").value) return smartHome(next);
          $("#visionState").textContent = qText("索引完成 · 刷新查看人物");
          return;
        }
        $("#visionState").textContent =
          qText("正在整理 ") + next.done + " / " + qCount(next.total, " 张");
        setTimeout(tick, 2500);
      } catch (e) {
        fail(e);
      }
    };
    setTimeout(tick, 2500);
  }
}
function albumCaption(a) {
  const role =
    a.role === "editor"
      ? qText("可投稿")
      : a.role === "viewer"
        ? qText("只读")
        : a.people
          ? qCount(a.people, " 位家人")
          : "";
  return [qCount(a.total, " 项"), a.role !== "owner" ? a.creator : "", role]
    .filter(Boolean)
    .join(" · ");
}
async function familyPanel(id) {
  const info = await api("albumInfo", { id });
  if (mode !== "album" || parent !== id) return;
  const owner = info.role === "owner",
    write = info.role !== "viewer";
  const roleNames = {
    "": qText("未加入"),
    viewer: qText("只读"),
    editor: qText("可投稿"),
  };
  const people = info.people
    .map(
      (u, i) =>
        `<label class="split member"><span class="ellipsis">${esc(u.name)}</span><select aria-label="${esc(u.name)}${qText(" 的相册权限")}" data-member="${i}">${opt(roleNames, u.role)}</select></label>`,
    )
    .join("");
  const links = info.links
    .map(
      (l, i) =>
        `<div class="split"><small>${qCount(l.total, " 项 · ")}${stamp(l.expires)}${qText(" 到期")}</small><button class="danger" data-unlink="${i}">${qText("撤销")}</button></div>`,
    )
    .join("");
  const notes = info.notes
    .map(
      (n, i) =>
        `<div class="entry"><div class="split"><small>${esc(n.name)} · ${stamp(n.created)}</small>${n.removable ? `<button data-remove-note="${i}">${qText("删除留言")}</button>` : ""}</div><p class="break">${esc(n.body)}</p></div>`,
    )
    .join("");
  modal(
    info.name,
    `<div class="familyPanel"><small>${esc(info.owner)}${qText(" 创建 · ")}${owner ? qText("我的相册") : roleNames[info.role]}</small>
 ${
   owner
     ? `<h3>${qText("邀请家人")}</h3><p>${qText("只读成员可查看和下载原件。可投稿成员还能添加自己的照片、视频和留言。位置可能保存在原件中。")}</p>${people || `<p>${qText("先在账号设置中添加家庭成员。")}</p>`}
 <hr><h3>${qText("在线分享")}</h3><p>${qText("链接仅包含当前由你添加的照片和视频。任何持有链接的人均可查看和下载原件。外网访问需要服务器可达。")}</p>
 <div class="split"><select id="valid" aria-label="${qText("链接有效期")}">${opt({ 1: qText("1 小时"), 24: qText("1 天"), 168: qText("7 天") }, "24")}</select><button id="publishAlbum" class="primary">${qText("生成只读链接")}</button></div>${links}`
     : `<p>${write ? qText("从时光选择自己的照片或视频，点「加入相册」即可投稿。") : qText("可以浏览和下载原件。")}</p><button id="leave" class="line">${qText("退出共享相册")}</button>`
 }
 <hr><h3>${qText("相册留言")}</h3>${write ? `<form id="noteForm" class="split"><input aria-label="${qText("相册留言")}" placeholder="${qText("写下这段回忆…")}" maxlength="300" required><button class="primary">${qText("发布")}</button></form>` : ""}
 ${notes || `<p>${qText("还没有留言")}</p>`}</div>`,
  );
  const run = async (action, args) => {
    await api(action, { id, ...args });
    await render();
    await familyPanel(id);
  };
  dialog.querySelectorAll("[data-member]").forEach(
    (select) =>
      (select.onchange = async () => {
        const person = info.people[+select.dataset.member],
          role = select.value;
        if (
          !role &&
          !confirm(
            qText(
              "移除成员后，对方的投稿和留言将从这本相册移除。原件保留在对方的资料库中。确认移除？",
            ),
          )
        ) {
          select.value = person.role;
          return;
        }
        select.disabled = true;
        try {
          await run("albumRole", { name: person.name, role });
        } catch (e) {
          select.disabled = false;
          select.value = person.role;
          fail(e);
        }
      }),
  );
  dialog.querySelectorAll("[data-unlink]").forEach(
    (b) =>
      (b.onclick = () =>
        run("revokeAlbumLink", {
          link: info.links[+b.dataset.unlink].id,
        }).catch(fail)),
  );
  dialog.querySelectorAll("[data-remove-note]").forEach(
    (b) =>
      (b.onclick = () =>
        run("removeAlbumNote", {
          note: info.notes[+b.dataset.removeNote].id,
        }).catch(fail)),
  );
  if (write)
    $("#noteForm").onsubmit = (e) => {
      e.preventDefault();
      run("albumNote", { body: $("#noteForm input").value }).catch(fail);
    };
  if (!owner)
    $("#leave").onclick = () =>
      form(
        qText("退出相册"),
        `<p>${qText("你的投稿和留言将从这本相册移除，原件保留。")}</p>`,
        async () => {
          await api("leaveAlbum", { id });
          mode = "albums";
          parent = "";
        },
        qText("确认退出"),
        "danger",
      );
  else
    $("#publishAlbum").onclick = async (e) => {
      const button = e.currentTarget;
      button.disabled = true;
      try {
        const data = await api("albumLink", { id, hours: +$("#valid").value });
        const url = location.origin + "/guest/" + data.token;
        modal(
          qText("只读链接"),
          `<p>${qCount(data.total, " 项 · ")}${stamp(data.expires)}${qText(" 到期。链接只显示这一次。")}</p><input id="linkValue" readonly value="${esc(url)}"><div class="foot"><button data-act="familyPanel">${qText("管理链接")}</button><button class="primary" data-act="copy">${qText("复制链接")}</button></div>`,
        );
      } catch (e) {
        button.disabled = false;
        fail(e);
      }
    };
}
function albumPicker(ids) {
  const choose = async (id) => {
    await api("collect", { id, ids });
    dialog.close();
    clearSelection();
    toast(qText("已加入相册"));
    await render();
  };
  modal(
    qText("加入相册"),
    btn("newCollect", "Plus", qText("新建相册"), "", "line") +
      "<hr>" +
      summary.albums
        .filter((a) => a.role !== "viewer")
        .map((a) =>
          row(
            "collect",
            "Album",
            a.name +
              (a.role === "editor"
                ? qText(" · 投稿给 ") + a.creator
                : a.people
                  ? qText(" · 与家人共享")
                  : ""),
            "",
            a.id,
          ),
        )
        .join(""),
  );
  dialog.querySelector("[data-act=newCollect]").onclick = () =>
    form(qText("新建相册"), field(qText("相册名称"), "name"), async (v) => {
      const { id } = await api("newAlbum", v);
      await api("collect", { id, ids });
      clearSelection();
    });
  dialog
    .querySelectorAll("[data-act=collect]")
    .forEach((b) => (b.onclick = () => choose(b.dataset.id).catch(fail)));
}
function info(f) {
  const m = f.meta;
  return `<div class="props">${[
    [qText("类型"), f.kind.toUpperCase()],
    [qText("大小"), bytes(f.size)],
    [qText("拍摄时间"), m.time],
    [qText("上传时间"), stamp(f.created)],
    [qText("相机"), m.camera],
    [qText("镜头"), m.lens],
    [qText("尺寸"), m.width && m.width + " × " + m.height],
    [qText("光圈"), m.f],
    [qText("焦距"), m.focal],
    [qText("快门"), m.exposure],
    ["ISO", m.iso],
    [
      qText("位置"),
      m.lat != null && m.lat.toFixed(4) + ", " + m.lon.toFixed(4),
    ],
    [qText("标签与备注"), f.note],
    [qText("上传者"), f.owner],
  ]
    .filter((x) => x[1])
    .map(
      ([k, v]) =>
        `<div class="split"><small>${k}</small><span class="break">${esc(v)}</span></div>`,
    )
    .join("")}<hr><small class="break">SHA-256<br>${esc(f.hash)}</small></div>`;
}
function videoViewer(screen, f, src) {
  let revision = 0;
  const select = $("#quality");
  async function play(choice) {
    const mark = ++revision;
    const current = () =>
      mark === revision && dialog.open && screen.isConnected;
    let quality = choice;
    if (quality === "auto")
      quality =
        innerWidth < 900 || navigator.connection?.saveData ? "720" : "1080";
    let url = src;
    if (quality !== "original") {
      if (select) select.title = qText("正在准备 ") + quality + "p";
      toast(qText("正在准备 ") + quality + qText("p，原画可继续播放"));
      while (current()) {
        const r = await api("prepareMedia", { id: f.id, quality });
        if (r.ready) break;
        await new Promise((resolve) => setTimeout(resolve, 1500));
      }
      url = "/media/" + f.id + "/" + quality;
    }
    const { mount } = await import("/vidstack.js");
    if (!current()) return;
    const position = screen.querySelector("video")?.currentTime || 0;
    releaseVideo();
    if (select)
      select.title = quality === "original" ? qText("原画") : quality + "p";
    mount(
      screen,
      url,
      quality === "original" ? f.name : qText("栖云 · ") + quality + "p.mp4",
      () => {
        if (!current()) return;
        screen.innerHTML = `<p>${qText("视频加载失败，请切换画质或下载原件。")}</p>`;
      },
    );
    const player = screen.querySelector("media-player");
    if (position)
      player?.addEventListener(
        "can-play",
        () => {
          player.currentTime = position;
        },
        { once: true },
      );
  }
  if (select)
    select.onchange = () =>
      play(select.value).catch((e) => {
        select.value = "original";
        toast(e.message);
        play("original").catch(fail);
      });
  play("original").catch(fail);
}
function preview(f, show = false) {
  prefetchPhoto(f);
  selected = f;
  zoom = 1;
  const src = "/file/" + f.id;
  const imageSrc =
    f.special && me.media?.photo
      ? "/media/" + f.id + "/display"
      : me.thumbnails?.preview &&
          /\.(jpe?g|bmp|png|webp)$/i.test(f.name) &&
          f.size > 512 * 1024
        ? "/preview/" + f.id
        : src;
  const extra =
    f.kind === "video" && me.media?.video
      ? `<select id="quality" aria-label="${qText("画质")}"><option value="original">${qText("原画")}</option><option value="auto">${qText("自动")}</option><option value="1080">1080p</option><option value="720">720p</option></select>`
      : f.motionId || f.meta.motion
        ? `<button id="motionToggle">${qText("动态照片")}</button>`
        : "";
  const media =
    f.kind === "image"
      ? `<img draggable="false" alt="${esc(f.name)}" src="${imageSrc}">`
      : f.kind === "video"
        ? `<p>${qText("视频加载中…")}</p>`
        : `<audio src="${src}" controls autoplay></audio>`;
  const list = playable();
  modal(
    f.name,
    `<div class="theater"><div class="viewer">${extra}${list.length > 1 ? btn("back", "ChevronLeft", "", "", "", qText("上一个")) : ""}<div class="screen">${media}</div>${list.length > 1 ? btn("forward", "ChevronRight", "", "", "", qText("下一个")) : ""}</div><section class="detail" ${show ? "" : "hidden"}>${info(f)}${f.mine ? btn("note", "Tag", qText("编辑标签"), "", "line") : ""}</section></div>
 <div class="playerbar"><small>${(flow?.start || 0) + list.indexOf(f) + 1} / ${flow?.total ?? list.length}</small>${f.kind === "image" ? btn("zoom", "ZoomIn", "", "", "", qText("缩放")) : ""}${f.mine ? btn("love", "Heart", "", "", f.star ? "liked" : "", qText("收藏")) + btn("oneAlbum", "FolderPlus", "", "", "", qText("加入相册")) : ""}${btn("info", "Info", "", "", "", qText("详细信息"))}<a href="${src}?download" download title="${qText("下载原件")}">${icon("Download")}</a>${btn("more", "Ellipsis", "", "", "", qText("更多"))}</div>`,
    "player",
  );
  if (f.kind === "image" && f.mine && me.profile !== "router") {
    dialog
      .querySelector(".head button")
      .insertAdjacentHTML(
        "beforebegin",
        btn("editPic", "Pencil", "", "", "", qText("编辑照片")),
      );
  }
  const screen = $(".screen");
  if (f.kind === "video") return videoViewer(screen, f, src);
  if ($("#motionToggle"))
    $("#motionToggle").onclick = () => {
      const motion = f.motionId
        ? "/file/" + f.motionId
        : "/media/" + f.id + "/motion";
      const video = document.createElement("video");
      video.controls = video.playsInline = video.autoplay = true;
      video.src = motion;
      screen.replaceChildren(video);
      screen.classList.remove("photo-pager", "zoomed");
      screen.onpointerdown = screen.ondblclick = null;
      const back = () => {
        if (screen.isConnected && dialog.open) preview(f, show);
      };
      video.onended = back;
      video.onerror = () => {
        toast(qText("动态片段不可用"));
        back();
      };
      $("#motionToggle").textContent = qText("静态照片");
      $("#motionToggle").onclick = back;
    };
  if (f.kind === "image") photoGestures(screen);
  screen.firstElementChild.onerror = () => {
    if (screen.firstElementChild.src?.includes("/preview/")) {
      screen.firstElementChild.src = src;
      return;
    }
    screen.innerHTML = `<p>${qText("浏览器无法预览该格式，请下载原件。")}</p>`;
  };
}
function scalePic() {
  const im = $(".screen img:not(.slide-preview)");
  if (im) {
    im.getAnimations().forEach((a) => a.cancel());
    if (im.src.includes("/preview/")) im.src = "/file/" + selected.id;
    zoom = zoom === 1 ? 2 : 1;
    im.style.transform = "scale(" + zoom + ")";
    $(".screen").classList.toggle("zoomed", zoom > 1);
  }
}
const playable = () =>
  items.filter((f) => !f.trash && ["image", "video", "audio"].includes(f.kind));
function adjacent(step) {
  const list = playable();
  const current = list.findIndex((f) => f.id === selected.id);
  if (
    flow &&
    ((current + step < 0 && flow.start > 0) ||
      (current + step >= list.length && flow.start + list.length < flow.total))
  )
    return;
  if (list.length > 1 && current >= 0)
    return list[(current + step + list.length) % list.length];
}
function flip(step) {
  const next = adjacent(step);
  if (next) preview(next, !$(".detail").hidden);
  else if (flow) {
    const old = selected,
      s = flow;
    extendFlow(step)
      .then(() => {
        if (s === flow && selected === old && dialog.open && adjacent(step))
          preview(adjacent(step), !$(".detail").hidden);
      })
      .catch(fail);
  }
}

function photoGestures(screen) {
  const image = screen.firstElementChild;
  screen.classList.add("photo-pager");
  screen.ondblclick = scalePic;
  let drag, neighbor;
  // Use the same fitted photo spacing as the native pager. Only the part
  // outside the central half of the drag travels through the letterbox bars.
  function fitted(img, axis) {
    const scale = Math.min(
      screen.clientWidth / img.naturalWidth,
      screen.clientHeight / img.naturalHeight,
    );
    return scale * (axis === "X" ? img.naturalWidth : img.naturalHeight);
  }
  function transform(track, d) {
    const { axis, size, gap = 0 } = track;
    const t = d / size;
    const outer = Math.max(0, 2 * Math.abs(t) - 1);
    return (
      "translate" + axis + "(" + (d - t * gap * (1 - outer * outer)) + "px)"
    );
  }
  function settle(el, track, from, to) {
    const frames = Array.from({ length: 11 }, (_, i) => ({
      transform: transform(track, from + ((to - from) * i) / 10),
    }));
    el.style.transform = frames[frames.length - 1].transform;
    return el.animate(frames, {
      duration: 190,
      easing: "cubic-bezier(.22,1,.36,1)",
    });
  }
  function reset() {
    neighbor?.remove();
    neighbor = null;
    if (drag && zoom === 1) image.style.transform = "";
    drag = null;
  }
  screen.onpointerdown = (e) => {
    if (!e.isPrimary) return reset();
    if (zoom !== 1 || e.button !== 0 || (!adjacent(1) && !adjacent(-1))) return;
    image.getAnimations().forEach((a) => a.cancel());
    drag = { id: e.pointerId, x: e.clientX, y: e.clientY, time: e.timeStamp };
    screen.setPointerCapture(e.pointerId);
  };
  function move(e) {
    if (!drag || drag.id !== e.pointerId) return;
    if (zoom !== 1) return reset();
    const x = e.clientX - drag.x,
      y = e.clientY - drag.y;
    if (!drag.axis) {
      if (Math.max(Math.abs(x), Math.abs(y)) < 9) return;
      drag.axis = Math.abs(x) >= Math.abs(y) ? "X" : "Y";
      drag.size =
        (drag.axis === "X" ? screen.clientWidth : screen.clientHeight) + 10;
    }
    const d = drag.axis === "X" ? x : y;
    drag.offset = Math.max(-drag.size, Math.min(drag.size, d));
    if (reducedMotion.matches) return;
    const step = d < 0 ? 1 : -1;
    if (step !== drag.step) {
      neighbor?.remove();
      neighbor = null;
      drag.step = step;
      drag.gap = 0;
      const next = adjacent(step);
      if (next?.kind === "image") {
        neighbor = new Image();
        neighbor.className = "slide-preview";
        neighbor.alt = "";
        neighbor.src = "/thumb/" + next.id;
        screen.append(neighbor);
        // Measure once per direction so a late thumbnail never shifts a drag.
        const thumb = files.querySelector(`img[src="/thumb/${next.id}"]`);
        if (image.naturalWidth) {
          const here = fitted(image, drag.axis);
          const there = thumb?.naturalWidth
            ? fitted(thumb, drag.axis)
            : drag.size - 10;
          drag.gap = Math.max(0, drag.size - 10 - (here + there) / 2);
        }
      }
    }
    image.style.transform = transform(drag, drag.offset);
    if (neighbor)
      neighbor.style.transform = transform(
        drag,
        drag.offset + step * drag.size,
      );
  }
  screen.onpointermove = move;
  screen.onpointercancel = screen.onlostpointercapture = reset;
  screen.onpointerup = (e) => {
    if (!drag || drag.id !== e.pointerId) return;
    move(e);
    if (!drag?.axis) return reset();
    const track = drag;
    const { size, offset, time } = track;
    const distance = Math.abs(offset);
    const step = offset < 0 ? 1 : -1;
    const commit =
      distance >= Math.min(72, size * 0.18) ||
      (distance >= 24 && distance / Math.max(1, e.timeStamp - time) > 0.48);
    const peek = neighbor;
    reset();
    if (!commit) {
      if (!reducedMotion.matches) {
        settle(image, track, offset, 0);
        if (peek) {
          screen.append(peek);
          settle(peek, track, offset + step * size, step * size).onfinish =
            () => peek.remove();
        }
      }
      return;
    }
    flip(step);
    const next = $(".screen.photo-pager");
    if (!next || next === screen || reducedMotion.matches) return;
    const incoming = next.firstElementChild;
    const start = offset + step * size;
    settle(incoming, track, start, 0);
    if (peek && !incoming.complete) {
      next.append(peek);
      settle(peek, track, start, 0);
      incoming.addEventListener("load", () => peek.remove(), { once: true });
    }
    image.className = "slide-preview";
    image.alt = "";
    image.onerror = null;
    next.append(image);
    settle(image, track, offset, -step * size).onfinish = () => image.remove();
  };
}
function findDialog() {
  modal(
    qText("搜索资料库"),
    `<input id="finder" placeholder="${qText("名称、标签、相机、日期")}" value="${esc(query)}"><div id="matches"></div>`,
  );
  const input = $("#finder");
  input.oninput = () => {
    clearTimeout(timer);
    timer = setTimeout(async () => {
      const term = input.value.trim();
      if (!term) {
        $("#matches").replaceChildren();
        return;
      }
      try {
        const data = await api("list", { mode: "search", search: term });
        if (!input.isConnected || term !== input.value.trim()) return;
        $("#matches").innerHTML =
          btn(
            "results",
            "Search",
            qText("查看 ") + qCount(data.total, " 项结果"),
            "",
            "row",
          ) +
          data.items
            .slice(0, 6)
            .map((f, i) =>
              row(
                "hit",
                f.kind === "folder" ? "Folder" : "File",
                f.name,
                "",
                i,
              ),
            )
            .join("");
        $("#matches")
          .querySelectorAll("[data-act=hit]")
          .forEach(
            (b) =>
              (b.onclick = () => {
                const f = data.items[+b.dataset.id];
                dialog.close();
                if (f.kind === "folder") navigate("all", f.id);
                else
                  navigate("search", "", term).then(() => {
                    selected = items.find((x) => x.id === f.id);
                    if (selected)
                      act({ dataset: { act: "open" }, closest: () => null });
                  });
              }),
          );
      } catch (e) {
        fail(e);
      }
    }, 180);
  };
  input.onkeydown = (e) => {
    if (e.key === "Enter") navigate("search", "", input.value.trim());
  };
}
function command() {
  modal(
    qText("快速前往"),
    `<input id="cmd" placeholder="${qText("输入命令或页面名称")}"><div id="cmds"></div>`,
  );
  const commands = [
    "timeline",
    "explore",
    "albums",
    "all",
    "star",
    "family",
    "sealed",
    "vault",
    "trash",
    ...(me.admin ? ["ops"] : []),
  ]
    .map((k) => [views[k][1], nav(k)])
    .concat([
      [qText("上传"), row("upload", "Upload", qText("上传文件"))],
      [qText("账号设置"), row("settings", "Settings", qText("账号设置"))],
      [qText("搜索"), row("find", "Search", qText("搜索资料库"))],
      [qText("锁定"), row("logout", "Lock", qText("立即锁定"))],
    ]);
  const input = $("#cmd");
  input.oninput = () =>
    ($("#cmds").innerHTML = commands
      .filter(([k]) => k.includes(input.value.trim()))
      .map((x) => x[1])
      .join(""));
  input.onkeydown = (e) => {
    if (e.key === "Enter") $("#cmds button")?.click();
  };
  input.oninput();
}

const kindNames = {
  image: qText("照片"),
  video: qText("视频"),
  audio: qText("音频"),
  doc: qText("文档及其他"),
  sealed: qText("密封包"),
  trash: qText("回收站"),
};
const eventNames = {
  albumLink: qText("生成只读链接"),
  revokeAlbumLink: qText("撤销链接"),
  albumNote: qText("发布"),
  removeAlbumNote: qText("删除留言"),
  leaveAlbum: qText("退出相册"),
  albumRole: qText("家人权限与只读链接"),
  visionStart: qText("开启本地索引"),
  visionClear: qText("清除智能索引"),
  personName: qText("保存名称"),
  personMerge: qText("合并分组"),
  editPhoto: qText("编辑照片"),
  discardSimilar: qText("相似照片"),
  login: qText("登录"),
  pairLogin: qText("扫码登录"),
  pairCreate: qText("生成配对码"),
  pairCancel: qText("撤销配对码"),
  logout: qText("退出登录"),
  createUser: qText("新增成员"),
  password: qText("修改密码"),
  revoke: qText("移除设备"),
  finish: qText("上传完成"),
  mkdir: qText("新建目录"),
  rename: qText("重命名"),
  move: qText("移动"),
  star: qText("更新收藏"),
  favorite: qText("批量收藏"),
  trash: qText("移入回收站"),
  restore: qText("还原"),
  purge: qText("永久删除"),
  cancel: qText("取消上传"),
  share: qText("更改共享"),
  publish: qText("批量共享"),
  discard: qText("批量回收"),
  collect: qText("加入相册"),
  uncollect: qText("移出相册"),
  newAlbum: qText("新建相册"),
  renameAlbum: qText("相册改名"),
  deleteAlbum: qText("删除相册"),
  annotate: qText("编辑标签"),
  poolTest: qText("存储测速"),
  poolDefault: qText("切换存储池"),
  rescan: qText("重新扫描"),
  scrub: qText("完整性抽检"),
  clean: qText("清理过期记录"),
  makeLink: qText("创建加密链接"),
  redeem: qText("读取密封包"),
  unlink: qText("撤销链接"),
  evict: qText("吊销登录"),
  disableLink: qText("禁用链接"),
};
function logs(data) {
  const entries = data.events.filter(
    (x) => !logFilter || x.action === logFilter,
  );
  return (
    entries
      .slice(0, panel === "events" ? 150 : 6)
      .map(
        (e) =>
          `<button data-act="event" data-id="${e.seq}" class="event"><code>#${e.seq}</code><span>${eventNames[e.action] || esc(e.action)}</span><small class="ellipsis">${esc(e.name)}</small><time>${stamp(e.at)}</time>${icon("ChevronRight", 15)}</button>`,
      )
      .join("") || `<p>${qText("暂无事件")}</p>`
  );
}
function dashboard(token, data) {
  const tabs = {
    overview: qText("总览"),
    pools: qText("存储池"),
    devices: qText("设备与成员"),
    tickets: qText("外链"),
    events: qText("事件流"),
  };
  title(
    qText("管理后台"),
    qText("栖云 · 系统运行状况"),
    btn("command", "Command", qText("命令面板"), "", "line"),
  );
  $("#filters").innerHTML = Object.entries(tabs)
    .map(([k, l]) => btn("panel", "", l, k, panel === k ? "active" : ""))
    .join("");
  opsData = data;
  drawOps(opsData);
  stream = setInterval(async () => {
    if (paused || dialog.open || document.hidden || seq !== token) return;
    try {
      const data = await api("ops");
      if (seq !== token || paused || dialog.open) return;
      opsData = data;
      if (panel === "events") $("#lines").innerHTML = logs(data);
      else if (panel === "overview" && $("#lines")) drawOps(data);
    } catch (e) {
      clearInterval(stream);
      fail(e);
    }
  }, 5000);
}
function drawOps(d) {
  const total = d.stats.reduce((n, s) => n + s.bytes, 0);
  const count = d.stats.reduce((n, s) => n + s.total, 0);
  const area = d.pools.find((x) => x.name === d.default);
  const graph = Array.from(
    { length: 14 },
    (_, i) =>
      d.history.find((x) => x.day === day(Date.now() / 1000 - (13 - i) * 86400))
        ?.bytes || 0,
  );
  const peak = Math.max(1, ...graph);
  const bars = graph
    .map(
      (v, i) =>
        `<i title="${day(Date.now() / 1000 - (13 - i) * 86400)} · ${bytes(v)}" style="height:${v ? Math.max(4, (100 * v) / peak) : 2}%"></i>`,
    )
    .join("");
  const colors = {
    image: "#498d94",
    video: "#245961",
    doc: "#88b9ac",
    audio: "#f2aa76",
    sealed: "#ba7059",
    trash: "#7c908c",
  };
  if (panel === "overview") {
    files.innerHTML = `<div class="metrics">${[
      [qText("原件占用"), bytes(total), "HardDrive"],
      [qText("存储对象"), count, "Layers"],
      [qText("登录设备"), d.devices.length, "Monitor"],
      [qText("待完成上传"), d.pending, "CloudUpload"],
    ]
      .map(
        ([k, v, i]) =>
          `<section class="inset"><div class="split"><small>${k}</small>${icon(i)}</div><b>${v}</b></section>`,
      )
      .join("")}</div>
 <div class="opsGrid"><section class="inset"><div class="split"><h2>${qText("存储构成")}</h2>${badge(qText("含回收站"))}</div><div class="volume">${d.stats.map((s) => `<i style="background:${colors[s.kind]};width:${(s.bytes / (total || 1)) * 100}%" title="${kindNames[s.kind]} · ${bytes(s.bytes)}"></i>`).join("")}</div>${d.stats.map((s) => `<div class="split"><i class="bulb" style="background:${colors[s.kind]}"></i><span class="grow">${kindNames[s.kind]}</span><code>${bytes(s.bytes)}</code></div>`).join("") || `<p>${qText("还没有文件")}</p>`}</section>
 <section class="inset"><div class="split"><h2>${qText("近 14 天存入")}</h2><code>${bytes(graph.reduce((a, b) => a + b, 0))}</code></div><div class="graph">${bars}</div><div class="split"><small>${qText("13 天前")}</small><small>${qText("今天")}</small></div><hr><p>${qText("当前写入 · ")}${esc(d.default)}${qText("　可用 ")}${area?.free != null ? bytes(area.free) : qText("未知")}</p></section></div>`;
  } else if (panel === "devices") {
    files.innerHTML = `<section class="inset pairing"><div class="split"><div><h2>${qText("扫码登录")}</h2><p>${qText("配对自己的手机，或为家人开通独立空间。")}</p></div><div class="actions">${btn("pairSelf", "Scan", qText("配对我的手机"), "", "line")}${btn("invite", "UserPlus", qText("邀请家人"), "", "primary")}</div></div>${pendingRows(d.pairings)}</section>
    <section class="inset"><div class="split"><h2>${qText("登录设备")}</h2>${badge(qCount(d.devices.length, " 个会话"))}</div>${d.devices.map((s) => `<div class="split device">${icon(s.device === qText("浏览器") ? "Monitor" : "Smartphone")}<div class="grow break">${esc(s.name)} · ${esc(s.device)}<p>${qText("最近活动 ")}${stamp(s.last)}${qText("　到期 ")}${date(s.until)}</p></div>${s.current ? badge(qText("当前设备")) : btn("evict", "", qText("吊销"), s.id, "danger")}</div>`).join("")}</section>
 <section class="inset"><div class="split"><h2>${qText("家庭成员")}</h2>${btn("createUser", "UserPlus", qText("添加成员"), "", "line")}</div>${d.members.map((x) => `<div class="split"><b class="grow break">${esc(x.name)}</b>${badge(x.admin ? qText("管理员") : x.managed ? qText("扫码成员") : qText("成员"))}<code>${bytes(x.bytes)}</code>${x.managed ? btn("pairMember", "Scan", qText("配对"), x.name, "line") : ""}</div>`).join("")}</section>`;
    return;
  } else if (panel === "pools") {
    files.innerHTML =
      d.pools
        .map(
          (
            x,
          ) => `<section class="inset"><div class="split">${icon("Database")}<h2 class="grow break">${esc(x.name === "local" ? qText("主存储 · local") : x.name)}</h2>${badge(x.name === d.default ? qText("默认写入") : qText("已配置"))}</div>
 <progress max="${x.total || 1}" value="${x.total - x.free}"></progress><p>${qText("原件 ")}${bytes(x.used)}${qText(" · 磁盘余量 ")}${x.free === null ? qText("不可用") : bytes(x.free) + " / " + bytes(x.total)}</p><div class="actions">${btn("poolTest", "Gauge", qText("读写测试"), x.name, "line")}${x.name !== d.default ? btn("poolDefault", "", qText("设为默认"), x.name, "line") : ""}</div></section>`,
        )
        .join("") +
      `<section class="inset"><h2>${qText("重新扫描")}</h2><p>${qText("从磁盘同步所有成员的文件和目录。请先完成上传并暂停外部写入。扫描会逐个校验内容，期间写入可能需要等待。磁盘缺失项将隐藏并保留索引，内容变更会取消家庭分享。")}</p><div class="actions">${btn("rescan", "RefreshCw", qText("重新扫描"), "", "line")}</div></section><section class="inset"><h2>${qText("维护")}</h2><p>${qText("抽检最多 10 个原件的 SHA-256。清理仅处理已删除对象、过期会话和过期外链。")}</p><div class="actions">${btn("scrub", "ShieldCheck", qText("完整性抽检"), "", "line")}${btn("clean", "Trash", qText("清理过期记录"), "", "line")}</div></section><p>${qText("可通过服务器 QIYUN_POOLS 配置额外挂载的硬盘或 NAS 目录。默认池只影响新上传。")}</p>`;
    return;
  } else if (panel === "tickets") {
    files.innerHTML = `<section class="inset"><h2>${qText("有效加密外链")}</h2>${ticketRows(d.links, true)}</section>`;
    return;
  } else files.replaceChildren();
  const select =
    panel === "events"
      ? `<select id="logFilter" aria-label="${qText("筛选事件")}">${opt({ "": qText("全部事件"), ...eventNames }, logFilter)}</select>`
      : "";
  files.insertAdjacentHTML(
    "beforeend",
    `<section class="inset"><div class="split"><h2 class="grow">${qText("事件流")}</h2>${select}${btn("pause", paused ? "Play" : "Pause", paused ? qText("继续") : qText("暂停"), "", "line")}</div><p>${paused ? qText("已暂停") : qText("每 5 秒刷新")}${qText(" · 最新序号 #")}${d.events[0]?.seq || 0}</p><div id="lines">${logs(d)}</div></section>`,
  );
}
function ticketRows(arr, admin = false) {
  return (
    arr
      .map(
        (x) =>
          `<div class="split device"><div class="grow break">${esc(x.name)} · ${bytes(x.size)}<p>${x.burn ? qText("一次性") : qText("已读取 ") + x.hits + qText(" 次")} · ${stamp(x.expires)}${qText(" 到期")}</p></div>${btn(admin ? "disableLink" : "unlink", "", qText("撤销"), x.id, "danger")}</div>`,
      )
      .join("") || `<p>${qText("暂无有效外链")}</p>`
  );
}

const MAX = 64 * 1024 * 1024;
function needCrypto() {
  if (!globalThis.crypto?.subtle)
    throw Error(qText("本地加密需要 HTTPS 或 localhost，请使用安全地址登录。"));
}
const entropy = (n) => crypto.getRandomValues(new Uint8Array(n));
const saveBlob = (blob, name) => {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 60000);
};
async function archive(arr, local = false) {
  if (!arr.length || arr.reduce((sum, f) => sum + f.size, 0) > MAX)
    throw Error(qText("请分批选择，单个压缩包最多 64 MB"));
  const files = Object.create(null);
  for (const [i, f] of arr.entries()) {
    const name = f.name.replace(/[\\/:*?"<>|]/g, "_");
    const r = local ? f : await fetch("/file/" + f.id);
    if (!local && !r.ok) throw Error(qText("读取原件失败"));
    files[String(i + 1).padStart(3, "0") + "_" + name] = new Uint8Array(
      await r.arrayBuffer(),
    );
  }
  return fflate.zipSync(files, { level: 0 });
}
async function keyFor(pass, salt) {
  const key = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(pass),
    "PBKDF2",
    false,
    ["deriveKey"],
  );
  return crypto.subtle.deriveKey(
    { name: "PBKDF2", salt, iterations: 600000, hash: "SHA-256" },
    key,
    { name: "AES-GCM", length: 256 },
    false,
    ["encrypt", "decrypt"],
  );
}
async function seal(zip, password) {
  needCrypto();
  const salt = entropy(16),
    iv = entropy(12);
  const key = password
    ? await keyFor(password, salt)
    : await crypto.subtle.generateKey({ name: "AES-GCM", length: 256 }, true, [
        "encrypt",
      ]);
  const data = await crypto.subtle.encrypt({ name: "AES-GCM", iv }, key, zip);
  const secret = password
    ? null
    : btoa(
        String.fromCharCode(
          ...new Uint8Array(await crypto.subtle.exportKey("raw", key)),
        ),
      );
  const blob = new Blob([password ? "QYV1" : "QYL1", salt, iv, data]);
  const name =
    (password ? qText("私密") : qText("外链")) +
    "-" +
    Array.from(entropy(5), (n) => n.toString(16).padStart(2, "0")).join("") +
    ".qyv";
  const { id } = await api("begin", { name, size: blob.size, sealed: true });
  try {
    for (let pos = 0; pos < blob.size; pos += 4194304)
      await request(
        "/chunk/" + id + "?offset=" + pos,
        "PUT",
        blob.slice(pos, pos + 4194304),
      );
    await api("finish", { id });
  } catch (e) {
    await api("cancel", { id }).catch(() => {});
    throw e;
  }
  return { id, secret };
}
async function decrypt(r, pass, secret) {
  needCrypto();
  if (!r.ok)
    throw Error(
      qText((await r.json().catch(() => ({}))).error) || qText("读取失败"),
    );
  const bytes = new Uint8Array(await r.arrayBuffer());
  const header = new TextDecoder().decode(bytes.subarray(0, 4));
  if (header === "QYL1" && !secret)
    throw Error(qText("这是外链副本。请使用生成时保存的完整链接解密。"));
  const key = secret
    ? await crypto.subtle.importKey(
        "raw",
        Uint8Array.from(atob(secret), (c) => c.charCodeAt(0)),
        { name: "AES-GCM" },
        false,
        ["decrypt"],
      )
    : await keyFor(pass, bytes.slice(4, 20));
  try {
    const zip = await crypto.subtle.decrypt(
      { name: "AES-GCM", iv: bytes.slice(20, 32) },
      key,
      bytes.slice(32),
    );
    return new Blob([zip], { type: "application/zip" });
  } catch {
    throw Error(qText("无法解密，请检查口令或链接是否完整。"));
  }
}
$("#privatePick").onchange = (e) => {
  const arr = Array.from(e.target.files);
  e.target.value = "";
  if (!arr.length) return;
  form(
    qText("创建密封包"),
    `<p>${qCount(arr.length, " 个文件 · 先在本机加密再上传。口令不会上传，丢失后无法恢复。")}</p>` +
      field(qText("独立口令，至少 10 个字符"), "pass", "", "password") +
      field(qText("再次输入"), "repeat", "", "password"),
    async (v) => {
      if (v.pass !== v.repeat) throw Error(qText("两次口令不同"));
      await seal(await archive(arr, true), v.pass);
      toast(qText("已上传加密文件"));
    },
    qText("加密并上传"),
  );
};
function shareLink(arr) {
  needCrypto();
  modal(
    qText("生成加密外链"),
    `<p>${qText("将在浏览器内加密 ")}${qCount(arr.length, " 个文件的 ZIP 副本。持有完整链接的人可下载。原件的存储方式不变。")}</p><label>${qText("有效期 ")}<select id="hours">${opt({ 1: qText("1 小时"), 24: qText("24 小时"), 168: qText("7 天") }, "24")}</select></label><label class="check"><input id="burn" type="checkbox">${qText("仅允许读取一次，传输中断也会失效")}</label><div class="foot"><button id="generate" class="primary">${qText("创建链接")}</button></div>`,
  );
  $("#generate").onclick = async (e) => {
    const b = e.target,
      burn = $("#burn").checked,
      hours = +$("#hours").value;
    b.disabled = true;
    b.textContent = qText("本地加密中…");
    dialog.oncancel = (ev) => ev.preventDefault();
    const close = dialog.querySelector("[data-act=close]");
    close.disabled = true;
    try {
      const { id, secret } = await seal(await archive(arr), null);
      const info = await api("makeLink", { id, burn, hours });
      const url =
        location.origin +
        "/#share=" +
        info.token +
        "&k=" +
        encodeURIComponent(secret);
      clearSelection();
      modal(
        qText("加密外链已创建"),
        `<p>${qText("请立即保存完整链接。密钥只在链接的 # 之后，无法从后台找回。访问者需能连接这台主机，且浏览器需要 HTTPS 或 localhost。")}</p><input readonly id="linkValue" value="${esc(url)}"><div class="foot">${btn("copy", "Copy", qText("复制链接"), "", "primary")}</div>`,
      );
      await render();
    } catch (err) {
      fail(err);
    } finally {
      b.disabled = false;
      b.textContent = qText("创建链接");
      close.disabled = false;
      dialog.oncancel = null;
    }
  };
}
function receive() {
  $("#sharePage").hidden = false;
  $("#receive").hidden = false;
  const params = new URLSearchParams(location.hash.slice(1));
  $("#receive").innerHTML =
    `<img class="mark qiyun-logo" src="/symbol.png" alt="${qText("栖云")}" /><h1>${qText("收到加密分享")}</h1><p>${qText("文件会在本机解密。一次性链接在开始读取时失效，请保持网络连接。")}</p><button class="primary" id="read">${qText("解密并下载 ZIP")}</button><p id="readStatus"></p><a href="/">${qText("返回栖云")}</a>`;
  $("#read").onclick = async (e) => {
    const b = e.target;
    b.disabled = true;
    try {
      needCrypto();
      const r = await fetch("/redeem", {
        method: "POST",
        headers: { "X-Qiyun": "1", "Content-Type": "application/json" },
        body: JSON.stringify({ token: params.get("share") }),
      });
      const blob = await decrypt(r, null, params.get("k"));
      saveBlob(blob, qText("栖云分享.zip"));
      b.textContent = qText("再次保存 ZIP");
      b.onclick = () => saveBlob(blob, qText("栖云分享.zip"));
    } catch (err) {
      $("#readStatus").textContent = err.message;
    } finally {
      b.disabled = false;
    }
  };
}
function more(f) {
  const dir = f.kind === "folder";
  const desc = `<p>${esc(f.owner)} · ${dir ? qText("文件夹") : bytes(f.size)} · ${date(f.created)}</p><hr>`;
  const body = f.trash
    ? row("restore", "RotateCcw", qText("恢复")) +
      row("purge", "Trash2", qText("永久删除"), "danger")
    : (dir
        ? ""
        : (f.kind === "sealed"
            ? row("unlock", "KeyRound", qText("本地解锁并导出"))
            : "") + link(f)) +
      (f.mine && !dir
        ? row("oneAlbum", "FolderPlus", qText("加入相册")) +
          row("note", "Tag", qText("标签与备注")) +
          row("oneLink", "Link2", qText("创建加密外链"))
        : "") +
      (f.mine
        ? row("star", "Star", f.star ? qText("取消收藏") : qText("加入收藏")) +
          (dir
            ? ""
            : row(
                "share",
                "Users",
                f.shared ? qText("停止分享") : qText("分享给家人"),
              )) +
          row("rename", "Pencil", qText("重命名")) +
          row("move", "FolderInput", qText("移动到")) +
          row("trash", "Trash2", qText("移入回收站"), "danger")
        : "");
  modal(
    f.name,
    desc +
      (mode === "album" &&
      (f.mine || summary.albums.find((a) => a.id === parent)?.role === "owner")
        ? row("removeSubmission", "Album", qText("从相册移除"))
        : "") +
      body +
      (f.hash
        ? '<hr><small class="break">SHA-256<br>' + f.hash + "</small>"
        : ""),
  );
}
function localOnly() {
  return ["localhost", "127.0.0.1", "[::1]", "0.0.0.0", "[::]"].includes(
    location.hostname,
  );
}
function pendingRows(list) {
  return list
    .map(
      (p) =>
        `<div class="split pendingPair"><span class="grow break">${esc(p.name)}<small class="ellipsis">${qText("待扫码 · ")}${new Date(p.expires * 1000).toLocaleTimeString()}${qText(" 失效")}</small></span>${btn("pairCancel", "", qText("撤销"), p.id, "danger")}</div>`,
    )
    .join("");
}
function inviteFamily() {
  modal(
    qText("免密邀请家人"),
    `<form id="inviteFamily"><p>${qText("为家人创建独立的普通成员账号。扫码成功后才会开通，不会共享你的私人文件。")}</p>${field(qText("成员账号"), "invite")}<p>${qText("可用汉字、字母、数字、减号或下划线。管理员可为扫码成员重新配对设备。")}</p><div class="foot"><button type="button" data-act="close">${qText("取消")}</button><button class="primary">${qText("生成邀请二维码")}</button></div></form>`,
  );
  const form = $("#inviteFamily");
  form.onsubmit = async (e) => {
    e.preventDefault();
    const button = form.querySelector(".primary");
    button.disabled = true;
    try {
      await showPair(form.elements.invite.value.trim());
    } catch (err) {
      fail(err);
    } finally {
      button.disabled = false;
    }
  };
}
async function showPair(invite, reuse = false) {
  if (localOnly()) {
    modal(
      qText("请从局域网地址打开"),
      `<p>${qText("当前地址只能在本机使用。请用栖云启动窗口显示的局域网地址或 HTTPS 域名打开网页，再生成配对码。")}</p>`,
    );
    return;
  }
  const grant = await api("pairCreate", {
    server: location.origin,
    invite,
    reuse,
  });
  const own = invite === undefined;
  if (!me) return;
  modal(
    own ? qText("配对我的手机") : qText("邀请家人加入"),
    `
    <div class="pairBody"><p class="break">${esc(grant.name)} · ${own ? (me.admin ? qText("管理员") : qText("我的账号")) : qText("普通成员")}</p>
    <canvas aria-label="${qText("一次性登录二维码")}"></canvas>
    <div class="pairClock" role="timer"></div>
    <p class="break">${esc(grant.server)}</p>
    <p>${qText("打开安卓栖云，点登录页地址旁的扫码图标。")}<br>${own ? qText("此码可登录你的账号，请勿转发。") : qText("仅交给这位家人，扫码后进入独立空间。")}</p></div>
    <div class="foot">${btn("pairCancel", "", qText("撤销配对码"), grant.id, "danger")}${btn("close", "", qText("关闭"), "", "line")}</div>`,
    "pairCode",
  );
  const canvas = $(".pairCode canvas"),
    clock = $(".pairClock"),
    ctx = canvas.getContext("2d");
  const n = Math.sqrt(grant.modules.length),
    scale = 8;
  canvas.height = canvas.width = (n + 8) * scale;
  ctx.fillStyle = "#fff";
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.fillStyle = "#102e31";
  for (let i = 0; i < grant.modules.length; i++)
    if (grant.modules[i] === "1")
      ctx.fillRect(
        (4 + (i % n)) * scale,
        (4 + Math.floor(i / n)) * scale,
        scale,
        scale,
      );
  const deadline = Date.now() + grant.ttl * 1000;
  const stop = () => {
    clearInterval(timer);
    clearInterval(check);
    canvas.width = 0;
  };
  const ended = (text) => {
    stop();
    if (!canvas.isConnected || !dialog.open) return;
    canvas.hidden = true;
    clock.textContent = text;
    clock.parentElement.lastElementChild.hidden = true;
    $(".pairCode .foot").innerHTML = btn(
      "close",
      "",
      qText("完成"),
      "",
      "primary",
    );
    render().catch(fail);
  };
  const tick = () => {
    if (!dialog.open || !canvas.isConnected) {
      stop();
      return;
    }
    const left = Math.ceil((deadline - Date.now()) / 1000);
    if (left <= 0) return ended(qText("二维码已过期，请重新生成"));
    clock.textContent =
      [Math.floor(left / 60), left % 60]
        .map((x) => String(x).padStart(2, "0"))
        .join(":") + qText(" 后失效 · 仅限一次");
  };
  let polling = false;
  const timer = setInterval(tick, 500);
  const check = setInterval(async () => {
    if (polling || document.hidden || !dialog.open || !canvas.isConnected)
      return;
    polling = true;
    try {
      const status = await api("pairStatus", { id: grant.id });
      if (status.state === "used") ended(qText("已登录 · ") + status.device);
      else if (status.state === "inactive")
        ended(qText("配对码已失效，请重新生成"));
    } catch {
      /* Local expiry still clears the QR if the connection drops. */
    } finally {
      polling = false;
    }
  }, 2500);
  tick();
  dialog.addEventListener(
    "close",
    () => {
      stop();
      if (me && mode === "ops") render().catch(fail);
    },
    { once: true },
  );
}

async function settings() {
  const [sessions, pending] = await Promise.all([
    api("sessions"),
    api("pairPending"),
  ]);
  modal(
    qText("账号与设备"),
    `<div class="split"><strong class="break">${esc(me.name)}</strong><small>${me.admin ? qText("管理员") : qText("家庭成员")}</small></div><p>${qText("个人占用 ")}${bytes(me.used)}${qText(" · 磁盘可用 ")}${bytes(me.free)}</p><hr>` +
      row("language", "Globe", qText("语言") + " · " + qOther) +
      row("pairSelf", "Scan", qText("配对我的手机")) +
      (me.admin ? row("invite", "Users", qText("免密邀请家人")) : "") +
      pendingRows(pending) +
      (me.admin ? row("createUser", "UserPlus", qText("添加家庭成员")) : "") +
      row("password", "LockKeyhole", qText("修改密码")) +
      row("backup", "Smartphone", qText("安卓手机备份")) +
      `<hr><strong>${qText("登录设备")}</strong>` +
      sessions
        .map(
          (s) =>
            `<div class="split"><span class="grow break">${esc(s.name)}<small class="ellipsis">${date(s.until)}${qText(" 到期")}</small></span>${s.current ? qText("当前设备") : `<button data-act="revoke" data-id="${s.id}">${qText("移除")}</button>`}</div>`,
        )
        .join("") +
      "<hr>" +
      row("logout", "LogOut", qText("退出登录"), "danger"),
  );
}

function drawTasks() {
  syncStatus();
  if (!dialog.open || dialog.dataset.panel !== "tasks") return;
  $("#jobs").innerHTML =
    tasks
      .map((task, index) => ({ task, index }))
      .filter(({ task }) => !task.done || tasks.length <= 100)
      .slice(0, 100)
      .map(
        ({ task: t, index: i }) =>
          `<div class="split"><span class="grow ellipsis">${esc(t.name)}</span><small>${t.done ? qText("已完成") : t.err ? qText("未完成") : Math.floor((t.pos / Math.max(1, t.size)) * 100) + "%"}</small></div><progress max="${t.size || 1}" value="${t.done ? t.size || 1 : t.pos}"></progress>${t.err ? `<p class="danger">${esc(t.err)}</p><button data-act="retry" data-id="${i}">${qText("重试")}</button><button data-act="drop" data-id="${i}">${qText("取消上传")}</button>` : ""}`,
      )
      .join("") ||
    `<p>${qText(tasks.length ? "已完成" : "当前没有传输任务")}</p>`;
}
async function queue() {
  modal(
    qText("传输任务"),
    `<div id="jobs"></div><hr><p>${qText("上传时请保持此页面打开。未完成的任务会占用磁盘空间。")}</p><div id="pending"></div>`,
    "tasks",
  );
  drawTasks();
  const unfinished = await api("pending");
  if ($("#pending"))
    $("#pending").innerHTML = unfinished
      .filter((f) => !tasks.some((t) => t.id === f.id))
      .map(
        (f) =>
          `<div class="split"><span class="ellipsis grow">${esc(f.name)}${qText(" · 未完成")}</span><button data-act="cancel" data-id="${f.id}">${qText("清理")}</button></div>`,
      )
      .join("");
}

const smallLimit = 4 * 1024 * 1024;
// Best effort, never turn an acknowledged original into a failed upload.
async function makeCover(entry, side) {
  let source = entry.source,
    url;
  try {
    if (
      !source &&
      /\.(mp4|mov|webm|m4v|mkv|avi|mts|m2ts)$/i.test(entry.file.name)
    ) {
      source = document.createElement("video");
      source.muted = true;
      source.playsInline = true;
      url = URL.createObjectURL(entry.file);
      await new Promise((resolve, reject) => {
        const timer = setTimeout(reject, 3500);
        source.onloadeddata = () => {
          clearTimeout(timer);
          resolve();
        };
        source.onerror = () => {
          clearTimeout(timer);
          reject();
        };
        source.src = url + "#t=0.1";
      });
    }
    if (!source) source = await createImageBitmap(entry.file);
    const w = source.videoWidth || source.width,
      h = source.videoHeight || source.height;
    if (!w || !h) return;
    const scale = Math.min(1, side / Math.max(w, h)),
      canvas = document.createElement("canvas");
    canvas.width = Math.max(1, Math.round(w * scale));
    canvas.height = Math.max(1, Math.round(h * scale));
    canvas
      .getContext("2d")
      .drawImage(source, 0, 0, canvas.width, canvas.height);
    return await new Promise((resolve) =>
      canvas.toBlob(resolve, "image/jpeg", 0.78),
    );
  } finally {
    source?.close?.();
    if (url) {
      source.removeAttribute("src");
      source.load();
      URL.revokeObjectURL(url);
    }
  }
}
let coverRetryAfter = 0;
async function sendCovers(entries, owner) {
  const policy = me?.thumbnails;
  if (policy?.v !== 1 || performance.now() < coverRetryAfter) return;
  const parts = [];
  let size = 0;
  const flush = async () => {
    if (!parts.length || owner !== tasks || !me) return;
    const response = await fetch("/thumb-batch", {
      method: "PUT",
      headers: { "X-Qiyun": "1" },
      body: new Blob(parts),
      redirect: "error",
      signal: AbortSignal.timeout(6000),
    }).catch(() => null);
    if (!response?.ok) coverRetryAfter = performance.now() + 30000;
    parts.length = 0;
    size = 0;
  };
  for (const entry of entries) {
    if (owner !== tasks || !me) return;
    if (!/^[a-f0-9]{128}$/.test(entry.id + entry.hash)) continue;
    const ext = entry.file?.name.split(".").pop().toLowerCase();
    if (
      !entry.source &&
      !(/^(mp4|mov|webm|m4v|mkv|avi|mts|m2ts)$/.test(ext)
        ? policy.video
        : /^(heic|heif|hif|avif|dng|raw|arw|nef|cr2|cr3|raf|rw2|orf|pef|srw)$/.test(
              ext,
            )
          ? policy.special
          : policy.client && /^(jpe?g|png|webp|gif|bmp)$/.test(ext))
    )
      continue;
    const jpeg = await makeCover(entry, Math.min(420, policy.side)).catch(
      () => null,
    );
    if (!jpeg?.size || jpeg.size > 98304) continue;
    if (size + 132 + jpeg.size > 2097152 || parts.length >= 96) await flush();
    const len = new DataView(new ArrayBuffer(4));
    len.setUint32(0, jpeg.size);
    parts.push(entry.id + entry.hash, len.buffer, jpeg);
    size += 132 + jpeg.size;
  }
  await flush();
}

let batchWidth = 16;
function smallGroup(start) {
  if (me?.batchV1 !== true) return [];
  const group = [];
  let size = 0;
  for (let i = start; i < tasks.length && group.length < batchWidth; i++) {
    const task = tasks[i];
    if (
      !task.file ||
      task.id ||
      task.err ||
      task.done ||
      task.size > smallLimit ||
      task.file.type.startsWith("video/") ||
      /\.(mov|mp4|m4v|webm|mkv|avi|mts|m2ts)$/i.test(task.name) ||
      size + task.size > 16 * 1024 * 1024
    )
      break;
    group.push(task);
    size += task.size;
  }
  // Retried requests keep their operation keys even if only one file remains.
  return group.length > 1 || group[0]?.key ? group : [];
}
function hexBytes(bytes) {
  return Array.from(bytes, (n) => n.toString(16).padStart(2, "0")).join("");
}
async function sendSmall(group) {
  const manifest = [];
  const owner = tasks;
  for (const t of group) {
    t.key ||= hexBytes(crypto.getRandomValues(new Uint8Array(32)));
    // WebCrypto may be unavailable on a plain HTTP LAN. The server still
    // computes and records SHA-256 for every original.
    if (crypto.subtle && !t.sha256) {
      const hash = await crypto.subtle.digest(
        "SHA-256",
        await t.file.arrayBuffer(),
      );
      t.sha256 = hexBytes(new Uint8Array(hash));
    }
    manifest.push({
      key: t.key,
      parent: t.parent,
      name: t.name,
      size: t.size,
      modified: Math.floor(t.file.lastModified / 1000),
      sha256: t.sha256,
    });
  }
  if (tasks !== owner || !me) return;
  const header = new TextEncoder().encode(JSON.stringify(manifest));
  const length = new ArrayBuffer(4);
  new DataView(length).setUint32(0, header.length);
  const data = new Blob([length, header, ...group.map((t) => t.file)]);
  const start = performance.now();
  const receipt = await request("/batch", "PUT", data);
  if (tasks !== owner || !me) return;
  if (
    receipt.items?.length !== group.length ||
    group.some((t, i) => {
      const f = receipt.items[i];
      return (
        !/^[a-f0-9]{64}$/.test(f?.id) ||
        !/^[a-f0-9]{64}$/.test(f?.sha256) ||
        (t.sha256 && t.sha256 !== f.sha256)
      );
    })
  )
    throw Error(qText("摘要不一致"));
  const elapsed = performance.now() - start;
  batchWidth =
    elapsed > 8000 || receipt.commitMs > 800
      ? Math.max(2, Math.floor(batchWidth / 2))
      : Math.min(32, batchWidth + 4);
  const covers = group.map((t, i) => ({
    id: receipt.items[i].id,
    hash: receipt.items[i].sha256,
    file: t.file,
  }));
  const albums = new Map();
  group.forEach((t, i) => {
    t.id = receipt.items[i].id;
    t.pos = t.size;
    t.done = true;
    t.file = null;
    if (t.album) {
      if (!albums.has(t.album)) albums.set(t.album, []);
      albums.get(t.album).push(t.id);
    }
  });
  await sendCovers(covers, owner).catch(() => {});
  for (const [id, ids] of albums) {
    if (tasks !== owner || !me) return;
    try {
      await api("collect", { id, ids });
    } catch {
      toast(qText("文件已上传，但未加入相册"));
    }
  }
}

async function run() {
  if (running) return;
  running = true;
  transferStart = performance.now();
  transferBaseline = tasks.filter((t) => t.done).length;
  syncStatus();
  try {
    const owner = tasks;
    for (let i = 0; i < tasks.length; i++) {
      if (!me || tasks !== owner) break;
      const t = tasks[i];
      if (t.done || t.err) continue;
      const group = smallGroup(i);
      if (group.length) {
        try {
          await sendSmall(group);
        } catch (e) {
          // A lost acknowledgement is ambiguous. Retry with the original keys.
          batchWidth = Math.max(2, Math.floor(batchWidth / 2));
          for (const item of group) {
            item.err = e.message;
            item.retryGroup = group;
          }
        }
        drawTasks();
        continue;
      }
      try {
        const info = t.id
          ? await api("status", { id: t.id })
          : await api("begin", {
              parent: t.parent,
              name: t.name,
              size: t.size,
              modified: Math.floor(t.file.lastModified / 1000),
            });
        t.id = info.id || t.id;
        t.pos = info.offset;
        while (t.pos < t.size) {
          const part = t.file.slice(t.pos, t.pos + 4194304);
          t.pos = (
            await request("/chunk/" + t.id + "?offset=" + t.pos, "PUT", part)
          ).offset;
          drawTasks();
        }
        const receipt = await api("finish", { id: t.id });
        t.done = true;
        await sendCovers(
          [{ id: t.id, hash: receipt.sha256, file: t.file }],
          owner,
        ).catch(() => {});
        if (t.album) {
          try {
            await api("collect", { id: t.album, ids: [t.id] });
          } catch {
            toast(qText("文件已上传，但未加入相册"));
          }
        }
        t.done = true;
        t.file = null;
      } catch (e) {
        t.err = e.message;
      }
      drawTasks();
    }
  } finally {
    running = false;
    syncStatus();
    if (!dialog.open)
      toast(
        tasks.some((t) => t.err)
          ? qText("部分上传失败，请查看传输任务")
          : qText("上传完成"),
      );
    await render();
  }
}
function add(batch) {
  if (!batch.length || !me) return;
  tasks.push(
    ...Array.from(batch, (file) => ({
      file,
      parent: mode === "all" ? parent : "",
      album: mode === "album" ? parent : "",
      name: file.name,
      size: file.size,
      pos: 0,
    })),
  );
  dialog.close();
  syncStatus();
  run().catch(fail);
}
pick.onchange = () => {
  add(pick.files);
  pick.value = "";
};
window.ondragover = (e) => {
  if (me && !dialog.open) {
    e.preventDefault();
    $("#drag").hidden = false;
  }
};
window.ondragleave = (e) => {
  if (!e.relatedTarget) $("#drag").hidden = true;
};
window.ondrop = (e) => {
  e.preventDefault();
  $("#drag").hidden = true;
  if (!dialog.open) add(e.dataTransfer.files);
};
window.onbeforeunload = (e) => {
  if (running) {
    e.preventDefault();
    e.returnValue = "";
  }
};
async function moveTo(p = "") {
  const { items: dirs, path } = await api("list", {
    mode: "folders",
    parent: p,
    sort: "name",
  });
  modal(
    qText("移动到"),
    `<p class="break">${qText("我的文件 / ")}${path.map((d) => esc(d.name)).join(" / ")}</p><hr>` +
      (p
        ? row("dest", "ArrowLeft", qText("上一级"), "", path.at(-2)?.id || "")
        : "") +
      dirs
        .filter((d) => d.kind === "folder" && d.id !== selected.id)
        .map((d) => row("dest", "Folder", d.name, "break", d.id))
        .join("") +
      `<div class="foot"><button class="primary" data-act="moveHere" data-id="${p}">${qText("移到这里")}</button></div>`,
  );
}
async function act(b) {
  const a = b.dataset.act,
    k = b.dataset.id;
  const el = b.closest(".item");
  if (el) selected = items.find((x) => x.id === el.dataset.id);
  const f = selected,
    id = f?.id;
  switch (a) {
    case "copyServer":
      return copyServer();
    case "showpass":
      return revealPassword($("#signin [name=password]").type === "password");
    case "collapse":
      document.body.classList.toggle("collapsed");
      return;
    case "command":
      return command();
    case "find":
      return findDialog();
    case "results":
      return navigate("search", "", $("#finder").value.trim());
    case "layout":
      layout = localStorage.qyView = k;
      return render();
    case "filter":
      filter = k;
      page = 0;
      clearSelection();
      return render();
    case "selectMode":
      selecting = !selecting;
      chosen.clear();
      selectbar();
      return;
    case "select":
      return toggle(f);
    case "selectAll":
      chosen =
        chosen.size === selectable().length
          ? new Set()
          : new Set(selectable().map((x) => x.id));
      selectbar();
      return;
    case "selectDay": {
      const keys = selectable()
        .filter((t) => day(t.shot) === k)
        .map((t) => t.id);
      const remove = keys.every((x) => chosen.has(x));
      keys.forEach((key) => (remove ? chosen.delete(key) : chosen.add(key)));
      selecting = true;
      selectbar();
      return;
    }
    case "curate":
      return curate();
    case "smart":
      return smartHome();
    case "familyPanel":
      return familyPanel(parent);
    case "removeSubmission":
      return form(
        qText("从相册移除"),
        `<p>${qText("保留投稿人的原件。")}</p>`,
        () => api("uncollect", { id: parent, ids: [id] }),
        qText("移除"),
      );
    case "album":
      return navigate("album", k);
    case "newAlbum":
      return form(
        qText("新建相册"),
        field(qText("相册名称"), "name"),
        (v) => api(a, v),
        qText("创建"),
      );
    case "renameAlbum":
      return form(
        qText("相册改名"),
        field(qText("相册名称"), "name", $("#title").textContent),
        (v) => api(a, { ...v, id: parent }),
      );
    case "deleteAlbum":
      return form(
        qText("删除相册"),
        `<p>${qText("仅移除相册，保留所有原件。")}</p>`,
        async () => {
          await api(a, { id: parent });
          mode = "albums";
          parent = "";
        },
        qText("删除"),
        "danger",
      );
    case "batchAlbum":
      if (mode === "album")
        return form(
          qText("从相册移除"),
          `<p>${qText("原文件保留在资料库。")}</p>`,
          async () => {
            await api("uncollect", { id: parent, ids: [...chosen] });
            clearSelection();
          },
          qText("移除"),
        );
      return albumPicker([...chosen]);
    case "oneAlbum":
      return albumPicker([id]);
    case "batchStar": {
      const on = items.some((f) => chosen.has(f.id) && !f.star);
      await api("favorite", { ids: [...chosen], on });
      clearSelection();
      toast(on ? qText("已收藏") : qText("已取消收藏"));
      break;
    }
    case "batchTrash":
      return form(
        qText("移入回收站"),
        `<p>${qCount(chosen.size, " 个文件会停止家庭共享，可从回收站恢复。之前单独创建的加密副本仍可独立使用。")}</p>`,
        async () => {
          await api("discard", { ids: [...chosen] });
          clearSelection();
        },
        qText("确认移入"),
        "danger",
      );
    case "export":
      if (chosen.size === 1) {
        const file = items.find((f) => chosen.has(f.id));
        const a = document.createElement("a");
        a.href = "/file/" + file.id + "?download";
        a.download = file.name;
        a.click();
        clearSelection();
        selectbar();
        return;
      }
      const originals = items.filter((f) => chosen.has(f.id));
      if (originals.reduce((n, f) => n + f.size, 0) > MAX) {
        return modal(
          qText("下载原件"),
          `<p>${qText("已选文件超过 64 MiB，请逐个下载，避免浏览器占用过多内存。")}</p>` +
            originals
              .map(
                (file) =>
                  `<a class="row" href="/file/${file.id}?download" download>${icon("Download")}<span class="ellipsis">${esc(file.name)}</span><small>${bytes(file.size)}</small></a>`,
              )
              .join(""),
        );
      }
      b.disabled = true;
      try {
        saveBlob(
          new Blob([await archive(originals)], {
            type: "application/zip",
          }),
          qText("栖云原件.zip"),
        );
        clearSelection();
        selectbar();
        return;
      } finally {
        b.disabled = false;
      }
    case "makeLink":
      return shareLink(items.filter((t) => chosen.has(t.id)));
    case "oneLink":
      return shareLink([f]);
    case "copy":
      $("#linkValue").select();
      if (navigator.clipboard)
        await navigator.clipboard.writeText($("#linkValue").value);
      else if (!document.execCommand("copy"))
        throw Error(qText("请长按链接复制"));
      b.textContent = qText("已复制");
      return;
    case "links":
      return modal(
        qText("加密外链"),
        ticketRows(summary.links) +
          `<hr><p>${qText("撤销会立即阻止新的读取。已创建的加密副本仍在私密空间，可以另行删除。")}</p>`,
      );
    case "privateInfo":
      return modal(
        qText("私密空间"),
        `<p>${qText("仅通过「加密上传」创建的密封包及加密外链副本在上传前加密。普通照片和安卓备份仍是原件。每包最多 64 MB，下载解密为 ZIP，须在 HTTPS 或 localhost 下使用。密封包口令和外链密钥无法找回。")}</p>`,
      );
    case "private":
      needCrypto();
      $("#privatePick").click();
      return;
    case "unlock":
      needCrypto();
      return form(
        qText("本地解锁"),
        field(qText("密封包口令"), "pass", "", "password"),
        async (v) => {
          const data = await decrypt(await fetch("/file/" + id), v.pass);
          saveBlob(data, qText("栖云解密.zip"));
        },
        qText("解密并导出 ZIP"),
      );
    case "editPic":
      return editPicture(f);
    case "info":
      $(".detail").hidden = !$(".detail").hidden;
      return;
    case "zoom":
      return scalePic();
    case "love":
      await api("favorite", { ids: [id], on: !f.star });
      f.star = !f.star;
      b.classList.toggle("liked", f.star);
      return render();
    case "note":
      return form(
        qText("标签与备注"),
        `<p>${qText("可为照片标注地点、人物或主题，方便搜索。")}</p><label>${qText("备注")}<input name="name" value="${esc(f.note)}" maxlength="300"></label>`,
        (v) => api("annotate", { ids: [id], ...v }),
        qText("保存"),
      );
    case "exploreTab":
      exploreTab = k;
      page = 0;
      memory = "";
      clearSelection();
      return render();
    case "month":
      page = 0;
      memory = k;
      clearSelection();
      return render();
    case "pin":
    case "mapIn":
    case "mapOut":
    case "mapReset":
      return focusPoint(a, k);
    case "panel":
      panel = k;
      paused = false;
      logFilter = "";
      return render();
    case "pause":
      paused = !paused;
      return render();
    case "event":
      return modal(
        qText("事件 #") + k,
        "<pre>" +
          esc(
            JSON.stringify(
              opsData.events.find((x) => String(x.seq) === k),
              null,
              2,
            ),
          ) +
          "</pre>",
      );
    case "evict":
      return form(
        qText("吊销设备"),
        `<p>${qText("此设备的会话将立即失效，重新登录后才能访问。")}</p>`,
        () => api(a, { session: +k }),
        qText("吊销"),
        "danger",
      );
    case "unlink":
    case "disableLink":
      return form(
        qText("撤销链接"),
        `<p>${qText("已下载的副本不受影响，之后无法再使用此链接读取。")}</p>`,
        () => api(a, { id: k }),
        qText("撤销"),
        "danger",
      );
    case "poolDefault":
      return form(
        qText("切换默认存储池"),
        `<p>${qText("新上传将写入 ")}` +
          esc(k) +
          `${qText("，已有原件不会移动。")}</p>`,
        () => api(a, { id: k }),
        qText("切换"),
      );
    case "rescan": {
      b.disabled = true;
      const label = b.innerHTML;
      b.textContent = qText("正在扫描…");
      try {
        const d = await api(a);
        modal(
          qText("重新扫描完成"),
          `<p>${qEnglish ? "Scanned " : qText("已读取 ")}${qCount(d.files, " 个文件和 ")}${qCount(d.folders, " 个目录。")}</p>
           <p>${qText("新增 ")}${d.added}${qText(" · 更新 ")}${d.updated}${qText(" · 移动 ")}${d.moved}${qText(" · 恢复 ")}${d.restored}${qText(" · 未变化 ")}${d.unchanged}</p>
           <p>${qText("本次新增缺失 ")}${qCount(d.missing, " 项。缺失项已隐藏，放回原处后可再次扫描恢复。")}</p>`,
        );
      } finally {
        b.innerHTML = label;
        b.disabled = false;
      }
      return;
    }
    case "poolTest":
    case "scrub":
    case "clean": {
      b.disabled = true;
      try {
        const d = await api(a, { id: k });
        modal(
          qText("操作结果"),
          "<p>" +
            (a === "poolTest"
              ? qText("1 MiB 写入、读取和核对通过，用时 ") + d.ms + " ms"
              : a === "scrub"
                ? qText("已检查 ") +
                  qCount(d.total, " 个原件，异常 ") +
                  qCount(d.bad, " 个。")
                : qText("已清理过期链接 ") +
                  qCount(d.tickets, " 条，过期会话 ") +
                  qCount(d.sessions, " 个。")) +
            "</p>",
        );
        return;
      } finally {
        b.disabled = false;
      }
    }
    case "menu":
      document.body.classList.add("open");
      return;
    case "hide":
      document.body.classList.remove("open");
      return;
    case "close":
      dialog.close();
      return;
    case "folder":
      return navigate("all", k);
    case "nav":
      return navigate(k);
    case "view":
      localStorage.qyFiles = fileLayout =
        fileLayout === "grid" ? "list" : "grid";
      return render();
    case "refresh":
      return render();
    case "next":
    case "prev":
      clearSelection();
      page += a === "next" ? 1 : -1;
      return render(true);
    case "upload":
      pick.click();
      return;
    case "queue":
      return queue();
    case "retry":
      for (const item of tasks[k].retryGroup || [tasks[k]]) {
        if (!item.done) item.err = null;
        delete item.retryGroup;
      }
      return run();
    case "drop":
      if (tasks[k].id) await api("cancel", { id: tasks[k].id });
      tasks.splice(+k, 1);
      await render();
      return queue();
    case "cancel":
      return form(
        qText("清理未完成的上传"),
        `<p>${qText("已接收的分块会被删除，备份需从头开始。")}</p>`,
        () => api(a, { id: k }),
        qText("清理"),
        "danger",
      );
    case "language":
      if (tasks.some((t) => !t.done && !t.err))
        return fail(new Error(qText("传输中，请稍后再切换语言")));
      return qSetLanguage();
    case "settings":
      document.body.classList.remove("open");
      return settings();
    case "backup":
      return modal(
        qText("安卓手机备份"),
        `<p>${qText("安装交付包中的栖云备份 APK。手机和主机连入同一网络，输入下方服务地址和你的账号，然后选择一个要备份的文件夹。")}</p><hr><strong class="break">` +
          esc(location.origin) +
          `</strong><hr><p>${qText("本机地址 localhost 或 127.0.0.1 仅适用于当前设备。手机请使用主机的局域网地址。普通浏览器也可直接上传文件。")}</p>`,
      );
    case "logout":
      await api("logout");
      location.reload();
      return;
    case "revoke":
      await api(a, { session: +k });
      return settings();
    case "password":
      return form(
        qText("修改密码"),
        field(qText("原密码"), "old", "", "password") +
          field(qText("新密码（至少 10 个字符）"), "password", "", "password") +
          `<p>${qText("修改后，其他设备需要重新登录。")}</p>`,
        (v) => api(a, v),
      );
    case "pairSelf":
      return showPair();
    case "invite":
      return inviteFamily();
    case "pairMember":
      return showPair(k, true);
    case "pairCancel":
      await api("pairCancel", { id: +k });
      toast(qText("配对码已撤销，已登录设备需单独吊销"));
      if (dialog.classList.contains("pairCode")) dialog.close();
      else if (dialog.open) await settings();
      return render();
    case "createUser":
      return form(
        qText("添加家庭成员"),
        field(qText("账号"), "name") +
          field(
            qText("初始密码（至少 10 个字符）"),
            "password",
            "",
            "password",
          ),
        async (v) => {
          await api(a, v);
          toast(qText("成员已添加"));
        },
        qText("添加"),
      );
    case "mkdir":
      return form(
        qText("新建文件夹"),
        field(qText("名称"), "name"),
        (v) => api(a, { ...v, parent }),
        qText("创建"),
      );
    case "open":
      if (!f.trash) {
        if (f.kind === "folder") return navigate("all", id);
        if (selecting && f.mine) return toggle(f);
        if (["image", "audio", "video"].includes(f.kind)) return preview(f);
      }
      return more(f);
    case "more":
      return more(f);
    case "forward":
    case "back":
      return flip(a === "back" ? -1 : 1);
    case "rename":
      return form(qText("重命名"), field(qText("名称"), "name", f.name), (v) =>
        api(a, { id, ...v }),
      );
    case "move":
    case "dest":
      return moveTo(k || "");
    case "moveHere":
      await api("move", { id, parent: k });
      break;
    case "trash":
    case "purge":
    case "share": {
      const [title, msg] =
        a === "trash"
          ? [qText("移入回收站"), qText("停止分享，之后可从回收站恢复。")]
          : a === "purge"
            ? [qText("永久删除"), qText("此操作无法撤销。")]
            : f.shared
              ? [qText("停止分享"), qText("家人将不能再通过共享区读取此文件。")]
              : [
                  qText("分享给家人"),
                  qText("所有已登录的家庭成员都可以查看和下载此文件。"),
                ];
      return form(
        title,
        '<p class="break">' + esc(f.name) + "</p><p>" + msg + "</p>",
        () => api(a, { id }),
        title,
        a === "purge" ? "danger" : "",
      );
    }
    case "restore":
    case "star":
      await api(a, { id });
      break;
    default:
      return;
  }
  dialog.close();
  await render();
}
document.addEventListener("click", (e) => {
  const b = e.target.closest("[data-act]");
  if (b) {
    if (b.closest("#cmds") && b.dataset.act === "upload") dialog.close();
    act(b).catch(fail);
  }
});

document.addEventListener("change", (e) => {
  if (e.target.id === "logFilter") {
    logFilter = e.target.value;
    $("#lines").innerHTML = logs(opsData);
  }
  if (e.target.id === "sort") {
    sort = e.target.value;
    page = 0;
    clearSelection();
    render().catch(fail);
  }
});
document.addEventListener(
  "error",
  (e) => {
    if (e.target.tagName === "IMG" && e.target.src.includes("/thumb/"))
      e.target.remove();
  },
  true,
);
document.onkeydown = (e) => {
  if (
    (e.ctrlKey || e.metaKey) &&
    e.key.toLowerCase() === "k" &&
    me &&
    !dialog.open
  ) {
    e.preventDefault();
    command();
  }
  if (
    dialog.open &&
    dialog.className === "player" &&
    !dialog.querySelector("media-player") &&
    ["ArrowLeft", "ArrowRight"].includes(e.key)
  )
    flip(e.key === "ArrowLeft" ? -1 : 1);
  if (e.key === "Escape" && !dialog.open) {
    clearSelection();
    selectbar();
    document.body.classList.remove("open");
  }
};
$("#search").oninput = (e) => {
  clearTimeout(timer);
  const value = e.target.value;
  timer = setTimeout(
    () => navigate(value.trim() ? "search" : "timeline", "", value).catch(fail),
    240,
  );
};
$("#host").textContent = location.host;
if (location.protocol === "https:")
  $("#loginNote").textContent = qText("已通过 HTTPS 连接");
if (location.hash.startsWith("#share=")) receive();
else start();

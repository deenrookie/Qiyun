"use strict";
const $ = (s) => document.querySelector(s),
  base = location.pathname + "/",
  dialog = $("dialog");
let photos = [],
  at = 0;
function show(i) {
  at = (i + photos.length) % photos.length;
  const f = photos[at],
    el = document.createElement(f.kind === "video" ? "video" : "img");
  $("article").replaceChildren(el);
  $("dialog b").textContent = f.name;
  $("small").textContent = at + 1 + " / " + photos.length;
  if (f.kind === "video") {
    el.controls = true;
    el.playsInline = true;
  }
  const special =
    /[.](heic|hif|heif|avif|dng|raw|arw|nef|cr2|cr3|raf|rw2|orf|pef|srw)$/i.test(
      f.name,
    );
  el.src = base + (special ? "display/" : "file/") + f.id;
  $("a").href = base + "file/" + f.id + "?download";
  if (!dialog.open) dialog.showModal();
}
$("dialog header button").onclick = () => dialog.close();
dialog.onclose = () => $("article").replaceChildren();
$("footer button").onclick = () => show(at - 1);
$("footer button:last-of-type").onclick = () => show(at + 1);
dialog.onkeydown = (e) => {
  if (e.target.tagName === "VIDEO") return;
  if (e.key === "ArrowRight") show(at + 1);
  if (e.key === "ArrowLeft") show(at - 1);
};
let start;
$("article").onpointerdown = (e) => {
  if (e.target.tagName === "IMG") start = [e.clientX, e.clientY];
};
$("article").onpointerup = (e) => {
  if (!start) return;
  const dx = e.clientX - start[0],
    dy = e.clientY - start[1],
    delta = Math.abs(dx) > Math.abs(dy) ? dx : dy;
  start = null;
  if (Math.abs(delta) > 55) show(at - Math.sign(delta));
};
fetch(base + "index", { credentials: "omit" })
  .then(async (res) => {
    if (!res.ok) throw Error(qText("链接已过期或已撤销"));
    const { name, items, expires } = await res.json();
    photos = items;
    $("h1").textContent = name;
    $("p").textContent =
      qCount(items.length, " 项　·　只读分享　·　") +
      new Date(expires * 1000).toLocaleString(qLocale) +
      qText(" 到期");
    items.forEach((f, i) => {
      const b = document.createElement("button"),
        v = f.kind === "video",
        image = document.createElement(v ? "video" : "img");
      b.setAttribute("aria-label", f.name);
      image.loading = "lazy";
      if (v) {
        image.preload = "none";
        image.poster = base + "thumb/" + f.id;
        image.muted = true;
        const tag = document.createElement("span");
        tag.textContent = qText("▶ 视频");
        b.append(tag);
      }
      image.src = base + (v ? "file/" : "thumb/") + f.id;
      b.append(image);
      b.onclick = () => show(i);
      $("section").append(b);
    });
  })
  .catch((e) => {
    $("h1").textContent = qText("暂时无法查看相册");
    $("p").textContent = e.message;
  });

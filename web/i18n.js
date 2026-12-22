// Translate UI literals before any user data is rendered. Never walk the live gallery.
const qEnglish = (() => {
  try {
    return localStorage.getItem("qiyun.language") === "en";
  } catch {
    return false;
  }
})();
const qLocale = qEnglish ? "en-US" : "zh-CN";
const qOther = qEnglish ? "简体中文" : "English";
function qText(key) {
  if (!qEnglish || typeof key !== "string") return key;
  const trim = key.trim();
  return Object.hasOwn(qEnglishText, trim)
    ? key.replace(trim, () => qEnglishText[trim])
    : key;
}
function qCount(n, unit) {
  const text = qText(unit);
  if (!qEnglish || n !== 1) return n + text;
  return (
    n +
    text.replace(
      /^(\s*)(items|photos|groups|members|days|files|sessions|slides|matches|results|times|places|folders|originals)\b/,
      (_, space, word) =>
        space + (word === "matches" ? "match" : word.slice(0, -1)),
    )
  );
}
function qMonth(key, year = false) {
  return new Date(key + "-01T12:00:00").toLocaleDateString(qLocale, {
    month: "long",
    year: year ? "numeric" : undefined,
  });
}
function qStory(name) {
  if (!qEnglish) return name;
  let m = /^(\d{4}) 年度回顾$/.exec(name);
  if (m) return m[1] + " in review";
  m = /^(\d{4}) 年 (\d+) 月 · 足迹$/.exec(name);
  if (m) return qMonth(m[1] + "-" + m[2].padStart(2, "0"), true) + " · Places";
  return name
    .split(" · ")
    .map((s) => (s === "特别喜欢" ? "Favorites" : qText(s)))
    .join(" · ");
}
function qSetLanguage() {
  try {
    localStorage.setItem("qiyun.language", qEnglish ? "zh" : "en");
  } catch {
    alert(qText("无法保存语言设置"));
    return;
  }
  location.reload();
}
document.documentElement.lang = qLocale;
if (qEnglish) {
  const manifest = document.querySelector('link[rel="manifest"]');
  if (manifest) manifest.href = "/en.webmanifest";
  document.title = qText(document.title);
  const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  while (walker.nextNode()) {
    const n = walker.currentNode;
    if (!n.parentElement.closest("script,style"))
      n.nodeValue = qText(n.nodeValue);
  }
  for (const el of document.body.querySelectorAll(
    "[title],[aria-label],[alt],[placeholder]",
  )) {
    for (const key of ["title", "aria-label", "alt", "placeholder"])
      if (el.hasAttribute(key))
        el.setAttribute(key, qText(el.getAttribute(key)));
  }
}
for (const el of document.querySelectorAll("[data-language]")) {
  el.textContent = qOther;
  el.lang = qEnglish ? "zh-CN" : "en";
  el.addEventListener("click", qSetLanguage);
}

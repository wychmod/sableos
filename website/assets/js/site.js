(() => {
  "use strict";
  const params = new URLSearchParams(location.search);
  const root = document.documentElement;
  const one = selector => document.querySelector(selector);
  const langButton = one("#language");
  const themeButton = one("#theme");
  const copy = one("#copy");

  function preference(key, allowed, fallback) {
    let saved;
    try { saved = localStorage.getItem("sableos-" + key); } catch {}
    return [params.get(key), saved].find(v => allowed.includes(v)) || fallback;
  }
  function save(key, value) {
    try { localStorage.setItem("sableos-" + key, value); } catch {}
  }
  const labels = [];
  for (const [attribute, target] of [["data-en", "textContent"], ["data-alt", "alt"], ["data-label", "ariaLabel"]]) {
    document.querySelectorAll("[" + attribute + "]").forEach(node => {
      const zh = node[target];
      labels.push(en => { node[target] = en ? node.getAttribute(attribute) : zh; });
    });
  }
  const title = document.title;
  const description = one('meta[name="description"]');
  const chineseDescription = description.content;
  function setLanguage(en) {
    root.lang = en ? "en" : "zh-CN";
    langButton.textContent = en ? "中文" : "EN";
    langButton.lang = en ? "zh-CN" : "en";
    document.title = en ? "SableOS · Self-hosted Java Agent runtime" : title;
    description.content = en ? "Run multiple Agents in one JAR. Start tasks from the CLI, web or cron and inspect model and tool calls." : chineseDescription;
    labels.forEach(apply => apply(en));
  }
  function setTheme(next) {
    root.dataset.theme = document.body.dataset.theme = next;
    themeButton.setAttribute("aria-pressed", String(next === "dark"));
  }
  setLanguage(preference("lang", ["en", "zh", "zh-CN"], "zh") === "en");
  setTheme(preference("theme", ["light", "dark"], matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light"));
  langButton.onclick = () => {
    setLanguage(root.lang !== "en");
    save("lang", root.lang);
  };
  themeButton.onclick = () => {
    setTheme(root.dataset.theme === "dark" ? "light" : "dark");
    save("theme", root.dataset.theme);
  };
  langButton.hidden = themeButton.hidden = copy.hidden = false;

  document.querySelectorAll(".controls").forEach(group => {
    group.hidden = false;
    const buttons = Array.from(group.querySelectorAll("[aria-controls]"));
    buttons.forEach((button, index) => {
      button.onclick = () => {
        for (const item of buttons) {
          item.setAttribute("aria-pressed", String(item === button));
          document.getElementById(item.getAttribute("aria-controls")).hidden = item !== button;
        }
      };
      button.onkeydown = event => {
        const offset = {ArrowLeft: -1, ArrowRight: 1}[event.key];
        if (!offset) return;
        event.preventDefault();
        const next = buttons[(index + offset + buttons.length) % buttons.length];
        next.focus();
        next.click();
      };
    });
  });

  let reset;
  copy.addEventListener("click", async () => {
    const code = one("pre:not([hidden]) code");
    try {
      await navigator.clipboard.writeText(code.textContent);
      copy.textContent = root.lang === "en" ? "Copied" : "已复制";
    } catch {
      const selection = window.getSelection();
      selection.selectAllChildren(code);
      copy.textContent = root.lang === "en" ? "Ctrl/Cmd+C" : "请手动复制";
    }
    clearTimeout(reset);
    reset = setTimeout(() => { copy.textContent = root.lang === "en" ? "Copy" : "复制"; }, 2200);
  });
})();

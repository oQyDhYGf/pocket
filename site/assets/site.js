// Fills in the latest release, and keeps the docs' contents in step with the reader.
(() => {
  "use strict";

  /* Latest release: direct JAR link and version, from the GitHub API.
     Without it, the button still opens the latest release page. */
  const REPO = "oQyDhYGf/pocket";
  const KEY = "pocket-release-v1";
  const buttons = document.querySelectorAll("[data-download]");
  const notes = document.querySelectorAll("[data-release]");

  const dateText = (iso) =>
    new Date(iso).toLocaleDateString("en-GB", { day: "numeric", month: "long", year: "numeric" });

  function show(release) {
    buttons.forEach((a) => {
      a.href = release.jar || release.page;
      const v = a.querySelector("[data-version]");
      if (v) v.textContent = release.version;
    });
    notes.forEach((el) => {
      el.textContent = `Version ${release.version}, released ${dateText(release.date)}. `;
      const link = document.createElement("a");
      link.href = release.page;
      link.textContent = "What's new";
      el.append(link);
    });
  }

  if (buttons.length || notes.length) {
    let cached = null;
    try {
      cached = JSON.parse(sessionStorage.getItem(KEY));
    } catch {}
    if (cached && Date.now() - cached.at < 3600e3) {
      show(cached);
    } else {
      fetch(`https://api.github.com/repos/${REPO}/releases/latest`, {
        headers: { Accept: "application/vnd.github+json" },
      })
        .then((r) => (r.ok ? r.json() : Promise.reject(r.status)))
        .then((json) => {
          const jar = (json.assets || []).find(
            (a) => /^pocket-.+\.jar$/.test(a.name) && !a.name.endsWith("-sources.jar"),
          );
          const release = {
            at: Date.now(),
            version: String(json.tag_name || "").replace(/^v/, ""),
            jar: jar ? jar.browser_download_url : null,
            page: json.html_url,
            date: json.published_at,
          };
          if (!release.version) return;
          try {
            sessionStorage.setItem(KEY, JSON.stringify(release));
          } catch {}
          show(release);
        })
        .catch(() => {});
    }
  }

  const features = document.getElementById("features");
  if (features) {
    const links = [...features.querySelectorAll(".tool-link")];
    const select = (link) => {
      for (const item of links) {
        const tool = item.closest(".tool");
        const selected = item === link;
        tool.querySelector(".guide").hidden = !selected;
        tool.querySelector(".shot").hidden = !selected;
        item.setAttribute("aria-expanded", String(selected));
      }
    };
    const mobile = matchMedia("(max-width: 760px)");
    const showPreview = (link) => {
      if (mobile.matches) link.scrollIntoView({ block: "start" });
      else if (features.getBoundingClientRect().top < document.querySelector(".site-header").offsetHeight)
        features.scrollIntoView();
    };
    const sync = () => {
      const match = links.find((link) => link.hash === location.hash);
      if (match) {
        select(match);
        requestAnimationFrame(() => showPreview(match));
      } else if (!location.hash) select(links[0]);
    };
    features.classList.add("interactive");
    select(links[0]);
    window.addEventListener("load", sync);
    window.addEventListener("hashchange", sync);
    for (const link of links) {
      link.addEventListener("click", (event) => {
        if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
        event.preventDefault();
        if (location.hash !== link.hash) history.pushState(null, "", link.hash);
        select(link);
        showPreview(link);
      });
    }
  }

  function modal(title, name) {
    const dialog = document.createElement("dialog");
    dialog.className = name;
    dialog.setAttribute("aria-label", title);
    dialog.innerHTML = '<header><strong></strong><button aria-label="Close">×</button></header>';
    dialog.querySelector("strong").textContent = title;
    dialog.querySelector("button").onclick = () => dialog.close();
    dialog.addEventListener("click", (event) => {
      if (event.target === dialog) dialog.close();
    });
    document.body.append(dialog);
    return dialog;
  }

  const viewer = modal("In-game screenshot", "viewer");
  const viewport = document.createElement("div");
  viewport.className = "viewport";
  viewport.tabIndex = 0;
  viewport.setAttribute("role", "region");
  viewport.setAttribute("aria-label", "Screenshot");
  const full = new Image();
  viewport.append(full);
  viewer.append(viewport);
  const scale = document.createElement("button");
  scale.className = "scale";
  viewer.querySelector("header button").before(scale);
  function setScale(actual) {
    viewport.classList.toggle("actual", actual);
    scale.textContent = actual ? "Fit to screen" : "Actual size";
    viewport.scrollLeft = (viewport.scrollWidth - viewport.clientWidth) / 2;
    viewport.scrollTop = (viewport.scrollHeight - viewport.clientHeight) / 2;
  }
  scale.onclick = () => setScale(!viewport.classList.contains("actual"));
  function updateScale() {
    scale.hidden = full.naturalWidth <= full.clientWidth && !viewport.classList.contains("actual");
  }
  new ResizeObserver(updateScale).observe(full);
  document.querySelectorAll(".shot").forEach((figure) => {
    const image = figure.querySelector("img");
    const preview = image.closest("picture") || image;
    const panel = preview.querySelector("source");
    const zoom = document.createElement("button");
    zoom.className = "zoom";
    zoom.title = "Enlarge screenshot";
    zoom.setAttribute("aria-haspopup", "dialog");
    preview.replaceWith(zoom);
    zoom.append(preview);
    zoom.onclick = () => {
      const selected = figure.querySelector('[aria-pressed="true"]');
      viewer.querySelector("strong").textContent = selected?.textContent || "In-game screenshot";
      // On small screens the preview can show a single panel. Always open the full UI.
      full.src = image.src;
      full.alt = image.alt;
      viewer.showModal();
      setScale(false);
      updateScale();
    };
    const options = figure.querySelectorAll("[data-shot]");
    const views = figure.querySelector(".views");
    if (views) views.hidden = false;
    const originalAlt = image.alt;
    options.forEach((button) => {
      button.onclick = () => {
        options.forEach((option) => option.setAttribute("aria-pressed", String(button === option)));
        const name = button.dataset.shot;
        if (panel) panel.srcset = new URL(name + "-panel.webp", image.src);
        image.src = new URL(name + ".webp", image.src);
        image.alt = button.dataset.alt || originalAlt;
      };
    });
  });

  // Search the published guide itself so new headings and commands are indexed automatically.
  const guide = document.querySelector(".prose");
  const search = document.querySelector(".search");
  const dialog = modal("Search docs", "finder");
  const input = document.createElement("input");
  input.type = "search";
  input.placeholder = "Try “diamond ore”";
  input.setAttribute("aria-label", "Search docs");
  const results = document.createElement("div");
  results.className = "results";
  dialog.append(input, results);
  let entries;
  function showResults() {
    if (!entries) return;
    const terms = input.value.toLowerCase().trim().split(/\s+/);
    results.replaceChildren();
    for (const { heading, body } of entries) {
      const title = heading.textContent;
      const text = (title + " " + body).toLowerCase();
      if (!terms.every((term) => text.includes(term))) continue;
      if (!input.value && heading.tagName !== "H2") continue;
      const link = document.createElement("a");
      link.href = (guide ? "" : "docs/") + "#" + heading.id;
      link.textContent = title;
      if (body && input.value) {
        const preview = document.createElement("small");
        const start = Math.max(0, body.toLowerCase().indexOf(terms[0]) - 38);
        preview.textContent =
          (start ? "…" : "") + body.slice(start, start + 130) + (body.length > start + 130 ? "…" : "");
        link.append(preview);
      }
      link.onclick = () => dialog.close();
      results.append(link);
    }
    if (!results.childElementCount) results.textContent = "No matches. Try a tool name or a shorter phrase.";
  }
  async function openSearch() {
    dialog.showModal();
    input.focus();
    input.select();
    if (!entries) {
      results.textContent = "Loading guide…";
      let root = guide;
      if (!root) {
        try {
          const response = await fetch("docs/");
          if (!response.ok) throw Error();
          root = new DOMParser().parseFromString(await response.text(), "text/html").querySelector(".prose");
        } catch {}
        if (!root) {
          location.href = search.href;
          return;
        }
      }
      entries = [...root.querySelectorAll("h2, h3")].map((heading) => {
        let body = "";
        for (
          let node = heading.nextElementSibling;
          node && !node.matches("h3");
          node = node.nextElementSibling
        ) {
          // textContent joins adjacent cells and commands separated by a line break.
          if (node.matches(".table-scroll")) {
            const copy = node.cloneNode(true);
            copy.querySelectorAll("th, td, br").forEach((part) => part.after(" "));
            body += " " + copy.textContent;
          } else body += " " + node.textContent;
        }
        return { heading, body: body.trim().replace(/\s+/g, " ") };
      });
    }
    showResults();
  }
  input.oninput = showResults;
  input.onkeydown = (event) => {
    if (event.key === "Enter") results.querySelector("a")?.click();
  };
  search.onclick = (event) => {
    event.preventDefault();
    openSearch();
  };
  document.addEventListener("keydown", (event) => {
    if (event.key === "/" && !event.metaKey && !event.ctrlKey && !document.querySelector("dialog[open]")) {
      event.preventDefault();
      openSearch();
    }
  });

  if (!guide) return;
  const orbit = guide.querySelector(".orbit");
  const slider = orbit.querySelector('[type="range"]');
  const textures = orbit.querySelector('[type="checkbox"]');
  const terrain = orbit.closest("figure").querySelector("img");
  const angles = ["Top down", "Left side", "Front left", "Front right", "Right side"];
  orbit.hidden = false;
  function previewTilt() {
    const index = slider.valueAsNumber;
    textures.disabled = index === 0;
    const style = textures.checked ? "orbit" : "flat-orbit";
    const view = index ? style + "-" + (index - 1) : "map-2d";
    terrain.src = "../assets/shots/" + view + ".webp";
    terrain.alt = angles[index] + " view of the lakeside cabin and dock" +
      (index && !textures.checked ? " in flat map colors" : "");
    slider.setAttribute("aria-valuetext", angles[index]);
  }
  previewTilt();
  textures.onchange = previewTilt;
  slider.oninput = previewTilt;
  if (location.hash === "#search") openSearch();
  const toc = document.querySelector(".toc");
  const details = toc.querySelector("details");
  const mobile = matchMedia("(max-width: 56rem)");
  const sync = () => (details.open = !mobile.matches);
  sync();
  mobile.addEventListener("change", sync);
  function collapseContents(event) {
    if (mobile.matches && event.target.closest("a")) details.open = false;
  }
  toc.addEventListener("click", collapseContents);
  results.addEventListener("click", collapseContents);
  const links = [...toc.querySelectorAll("a")];
  const headings = links.map((link) => document.getElementById(link.hash.slice(1)));
  let current;
  function trackHeading() {
    const index = headings.findLastIndex((h) => h.getBoundingClientRect().top <= 155);
    const next = links[Math.max(index, 0)];
    if (next === current) return;
    current?.removeAttribute("aria-current");
    current = next;
    current.setAttribute("aria-current", "true");
    if (!mobile.matches) {
      const top = current.getBoundingClientRect().top - toc.getBoundingClientRect().top;
      if (top < 0 || top + current.offsetHeight > toc.clientHeight)
        toc.scrollTop += top - toc.clientHeight / 2;
    }
  }
  trackHeading();
  window.addEventListener("scroll", trackHeading, { passive: true });
})();

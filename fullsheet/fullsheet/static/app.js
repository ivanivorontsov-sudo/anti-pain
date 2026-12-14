const state = {
  hasImage: false,
  test: false,
  papers: [],
  paper: "photo-10x15",
  borderless: true,
  target: null,
};

const fileInput = document.querySelector("#file");
const papersBox = document.querySelector("#papers");
const expansionsBox = document.querySelector("#expansions");
const printersBox = document.querySelector("#printers");
const preview = document.querySelector("#preview");
const sheet = document.querySelector("#sheet");
const empty = document.querySelector("#empty");
const caption = document.querySelector("#caption");
const note = document.querySelector("#note");
const status = document.querySelector("#status");
const printButton = document.querySelector("#print");
const replaceButton = document.querySelector("#replace");
const borderlessInput = document.querySelector("#borderless");
const hostInput = document.querySelector("#host");

let viewToken = 0;

function setStatus(text, bad = false) {
  status.textContent = text || "";
  status.classList.toggle("bad", bad);
}

async function readJson(response) {
  const data = await response.json();
  if (!response.ok || data.error) {
    throw new Error(data.error || "не получилось");
  }
  return data;
}

function settingsQuery() {
  const fit = document.querySelector('input[name="fit"]:checked').value;
  const expansion = document.querySelector('input[name="expansion"]:checked').value;
  return new URLSearchParams({
    paper: state.paper,
    borderless: state.borderless ? "1" : "0",
    expansion,
    fit,
  });
}

function selectedTarget() {
  const manual = hostInput.value.trim();
  if (state.target && state.target.kind === "manual") {
    return { kind: "tcp", host: manual, port: 9100 };
  }
  return state.target;
}

function updatePrintEnabled() {
  const target = selectedTarget();
  const hostOk = !target || target.kind !== "tcp" || target.host;
  printButton.disabled = !(state.hasImage && target && hostOk);
}

function renderPapers() {
  papersBox.replaceChildren();
  for (const paper of state.papers) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "chip";
    button.textContent = paper.title;
    button.setAttribute("aria-pressed", paper.id === state.paper ? "true" : "false");
    button.addEventListener("click", () => {
      state.paper = paper.id;
      state.borderless = paper.officialBorderless;
      borderlessInput.checked = state.borderless;
      renderPapers();
      if (state.test) {
        loadTest();
      } else {
        refreshView();
      }
    });
    papersBox.appendChild(button);
  }
}

function renderExpansions(items) {
  expansionsBox.replaceChildren();
  for (const item of items) {
    const label = document.createElement("label");
    const input = document.createElement("input");
    input.type = "radio";
    input.name = "expansion";
    input.value = item.id;
    input.checked = item.id === "driver";
    const span = document.createElement("span");
    span.textContent = item.title;
    label.append(input, span);
    input.addEventListener("change", refreshView);
    expansionsBox.appendChild(label);
  }
}

function fillSelect(id, items, selected) {
  const select = document.querySelector(id);
  select.replaceChildren();
  for (const item of items) {
    const option = document.createElement("option");
    option.value = item.id;
    option.textContent = item.title;
    option.selected = item.id === selected;
    select.appendChild(option);
  }
}

function renderPrinters(printers) {
  printersBox.replaceChildren();
  const manual = document.createElement("button");
  manual.type = "button";
  manual.className = "printer";
  manual.setAttribute("aria-pressed", state.target && state.target.kind === "manual" ? "true" : "false");
  const title = document.createElement("strong");
  title.textContent = "Адрес вручную";
  const detail = document.createElement("small");
  detail.textContent = "IP с чека настроек принтера, порт 9100";
  manual.append(title, detail);
  manual.addEventListener("click", () => {
    state.target = { kind: "manual" };
    renderPrinters(printers);
    updatePrintEnabled();
  });
  printersBox.appendChild(manual);

  if (!printers.length) {
    const hint = document.createElement("p");
    hint.className = "note";
    hint.textContent = "В сети пока никого. На Windows здесь появятся очереди, в том числе USB.";
    printersBox.appendChild(hint);
  }

  for (const printer of printers) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "printer";
    const same = state.target
      && state.target.kind === printer.kind
      && (printer.kind === "tcp" ? state.target.host === printer.host : state.target.name === printer.name);
    button.setAttribute("aria-pressed", same ? "true" : "false");
    const name = document.createElement("strong");
    name.textContent = printer.label;
    const about = document.createElement("small");
    about.textContent = printer.detail;
    button.append(name, about);
    button.addEventListener("click", () => {
      state.target = printer.kind === "tcp"
        ? { kind: "tcp", host: printer.host, port: printer.port || 9100 }
        : { kind: "windows", name: printer.name };
      hostInput.value = printer.kind === "tcp" ? printer.host : hostInput.value;
      renderPrinters(printers);
      updatePrintEnabled();
    });
    printersBox.appendChild(button);
  }
}

async function refreshPrinters() {
  setStatus("Ищу принтеры…");
  try {
    const data = await readJson(await fetch("/api/printers"));
    const preferred = data.printers.find((item) => item.preferred) || data.printers[0];
    if (preferred && (!state.target || state.target.kind === "manual" && !hostInput.value.trim())) {
      state.target = preferred.kind === "tcp"
        ? { kind: "tcp", host: preferred.host, port: preferred.port || 9100, label: preferred.label }
        : { kind: "windows", name: preferred.name };
      if (preferred.kind === "tcp") hostInput.value = preferred.host;
    }
    renderPrinters(data.printers);
    setStatus(data.printers.length ? `Найдено: ${data.printers.length}` : "Впишите IP принтера");
  } catch (error) {
    setStatus(error.message, true);
  }
  updatePrintEnabled();
}

async function refreshView() {
  if (!state.hasImage) {
    sheet.hidden = true;
    empty.hidden = false;
    replaceButton.hidden = true;
    caption.textContent = "Сначала выберите фотографию.";
    updatePrintEnabled();
    return;
  }
  const token = ++viewToken;
  const query = settingsQuery().toString();
  try {
    const plan = await readJson(await fetch(`/api/plan?${query}`));
    if (token !== viewToken) return;
    note.textContent = plan.note;
    note.classList.toggle("warn", plan.warning);
    const crop = plan.cropPercent > 0 ? ` Обрезано ${plan.cropPercent}% кадра.` : " Кадр входит целиком.";
    const turn = plan.rotated ? " Повёрнуто под лист." : "";
    caption.textContent = `${plan.title}, ${plan.sheet}.${crop}${turn}`;
    preview.src = `/api/preview.jpg?${query}&t=${token}`;
    sheet.hidden = false;
    empty.hidden = true;
    replaceButton.hidden = false;
  } catch (error) {
    if (token !== viewToken) return;
    setStatus(error.message, true);
  }
  updatePrintEnabled();
}

async function upload(file) {
  if (!file) return;
  setStatus("Читаю файл…");
  state.test = false;
  try {
    const response = await fetch("/api/image", {
      method: "POST",
      headers: { "Content-Type": file.type || "application/octet-stream" },
      body: file,
    });
    await readJson(response);
    state.hasImage = true;
    await refreshView();
    setStatus(file.name);
  } catch (error) {
    setStatus(error.message, true);
  }
}

async function loadTest() {
  setStatus("Собираю пробный лист…");
  state.test = true;
  try {
    await readJson(await fetch(`/api/test-sheet?${settingsQuery()}`, { method: "POST" }));
    state.hasImage = true;
    await refreshView();
    setStatus("Пробный лист: цветные полосы должны дойти до края бумаги.");
  } catch (error) {
    setStatus(error.message, true);
  }
}

document.querySelector("#pick").addEventListener("click", () => fileInput.click());
replaceButton.addEventListener("click", () => fileInput.click());
fileInput.addEventListener("change", () => {
  const [file] = fileInput.files;
  upload(file);
  fileInput.value = "";
});

const stage = document.querySelector("#stage");
stage.addEventListener("dragover", (event) => {
  event.preventDefault();
});
stage.addEventListener("drop", (event) => {
  event.preventDefault();
  const file = event.dataTransfer.files && event.dataTransfer.files[0];
  upload(file);
});

borderlessInput.addEventListener("change", () => {
  state.borderless = borderlessInput.checked;
  if (state.test) loadTest();
  else refreshView();
});

for (const input of document.querySelectorAll('input[name="fit"]')) {
  input.addEventListener("change", refreshView);
}

hostInput.addEventListener("input", () => {
  state.target = { kind: "manual" };
  const buttons = printersBox.querySelectorAll(".printer");
  buttons.forEach((button, index) => button.setAttribute("aria-pressed", index === 0 ? "true" : "false"));
  updatePrintEnabled();
});

document.querySelector("#refresh").addEventListener("click", refreshPrinters);
document.querySelector("#test").addEventListener("click", loadTest);

document.querySelector("#form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const target = selectedTarget();
  if (!target || (target.kind === "tcp" && !target.host)) {
    setStatus("Укажите принтер или его IP.", true);
    return;
  }
  printButton.disabled = true;
  setStatus("Печатаю…");
  try {
    const data = await readJson(await fetch("/api/print", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        target,
        paper: state.paper,
        borderless: state.borderless,
        expansion: document.querySelector('input[name="expansion"]:checked').value,
        fit: document.querySelector('input[name="fit"]:checked').value,
        media: document.querySelector("#media").value,
        quality: document.querySelector("#quality").value,
        copies: Number(document.querySelector("#copies").value || 1),
      }),
    }));
    const detail = data.note ? ` ${data.note}` : "";
    if (data.via === "driver") {
      setStatus(`Отправлено в драйвер «${data.target}».${detail}`);
    } else {
      const megabytes = (data.bytes / (1024 * 1024)).toFixed(1).replace(".", ",");
      setStatus(`Ушло на ${data.target}: ${megabytes} МБ, копий ${data.copies}.${detail}`);
    }
  } catch (error) {
    setStatus(error.message, true);
  }
  updatePrintEnabled();
});

async function boot() {
  const meta = await readJson(await fetch("/api/meta"));
  state.papers = meta.papers;
  state.paper = meta.defaultPaper;
  renderPapers();
  renderExpansions(meta.expansions);
  fillSelect("#media", meta.media, "glossy");
  fillSelect("#quality", meta.qualities, "high");
  note.textContent = "На 10×15, 9×13, 16:9 и открытке L3260 печатает без полей. На A4 это уже эксперимент.";
  await refreshPrinters();
}

boot().catch((error) => setStatus(error.message, true));

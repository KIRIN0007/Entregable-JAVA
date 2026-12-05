"use strict";

const get = (id) => document.getElementById(id);
const featuredFilm = "interestelar";
const modelNames = {
  hybrid: "Híbrido",
  content: "Por contenido",
  collaborative: "Colaborativo",
  tree: "Árbol de decisión",
  popular: "Popularidad"
};
const traversalText = {
  preorder: "Nodo actual → rama izquierda → rama derecha.",
  inorder: "Rama izquierda → nodo actual → rama derecha.",
  postorder: "Rama izquierda → rama derecha → nodo actual."
};
const compactGrid = matchMedia("(max-width: 1120px)");
const tabletGrid = matchMedia("(max-width: 765px)");
const mobileGrid = matchMedia("(max-width: 580px)");
const state = {
  movies: [],
  moviesById: new Map(),
  movieImages: {},
  profiles: [],
  recommendations: [],
  history: new Map(),
  recommendationRequest: null,
  catalogRequest: null,
  searchTimer: null,
  profile: null,
  showingAll: false,
  evaluation: null,
  evaluationPending: false,
  tree: null,
  treePending: false,
  filmRequest: null,
  dialogVersion: 0,
  dialogTrigger: null,
  dialogMovie: null,
  ratingPending: null,
  selectedRating: 0
};

const number = new Intl.NumberFormat("es-PE", { maximumFractionDigits: 2 });
const exact = new Intl.NumberFormat("es-PE", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const percent = new Intl.NumberFormat("es-PE", { style: "percent", maximumFractionDigits: 1 });
const percentRounded = new Intl.NumberFormat("es-PE", { style: "percent", maximumFractionDigits: 0 });

function readPreference(key) {
  try {
    return localStorage.getItem(`streamflix.${key}`);
  } catch {
    return null;
  }
}

function savePreference(key, value) {
  try {
    localStorage.setItem(`streamflix.${key}`, value);
  } catch {
    // The current session works when browser storage is disabled.
  }
}

async function request(path, options) {
  const response = await fetch(path, options);
  if (!response.ok) {
    throw new Error(`HTTP ${response.status}`);
  }
  return response.json();
}

function element(tag, text, className) {
  const node = document.createElement(tag);
  node.textContent = text;
  if (className) node.className = className;
  return node;
}

function option(value, text) {
  const node = element("option", text);
  node.value = value;
  return node;
}

function showNotice(node, message, retry) {
  node.replaceChildren(message);
  node.classList.toggle("error", Boolean(retry));
  node.hidden = !message;
  if (retry) {
    const button = element("button", "Reintentar", "small-button");
    button.type = "button";
    button.addEventListener("click", retry);
    node.append(button);
  }
}

function navigate() {
  const anchor = location.hash.slice(1);
  if (anchor === "contenido") return;
  const route = ({ seleccion: "para-ti", evaluacion: "laboratorio", arbol: "laboratorio" })[anchor]
    ?? (anchor === "catalogo" || anchor === "laboratorio" ? anchor : "para-ti");

  document.querySelectorAll("[data-view]").forEach((view) => { view.hidden = view.dataset.view !== route; });
  document.querySelectorAll("[data-route]").forEach((link) => {
    if (link.dataset.route === route) link.setAttribute("aria-current", "page");
    else link.removeAttribute("aria-current");
  });
  document.title = `${({ "para-ti": "Para ti", catalogo: "Catálogo", laboratorio: "Laboratorio" })[route]} · StreamFlix`;
  const target = get(anchor);
  if (target) {
    target.scrollIntoView({ block: "start" });
    target.focus({ preventScroll: true });
  } else {
    window.scrollTo(0, 0);
  }
  if (route === "laboratorio") {
    loadEvaluation();
    loadTree();
  }
}

async function loadCatalog() {
  const error = get("startup-error");
  error.hidden = true;
  get("retry-startup").disabled = true;
  try {
    const [{ movies, profiles, genres }, movieImages] = await Promise.all([
      request("/api/catalog"),
      request("/assets/imagenes-peliculas.json").catch(() => ({}))
    ]);
    state.movies = movies;
    state.moviesById = new Map(movies.map((movie) => [movie.id, movie]));
    state.movieImages = movieImages;
    state.profiles = profiles;
    get("hero-film").hidden = !state.moviesById.has(featuredFilm);

    const profilesSelect = get("profile-select");
    profilesSelect.replaceChildren(...profiles.map((profile) => option(profile.id, profile.name)));
    profilesSelect.disabled = !profiles.length;
    const savedProfile = profiles.find((profile) => profile.id === readPreference("profile"));
    profilesSelect.value = savedProfile?.id ?? profiles[0]?.id ?? "";
    get("genre-select").replaceChildren(option("", "Todos los géneros"), ...genres.map((genre) => option(genre, genre)));
    get("model-select").value = Object.hasOwn(modelNames, readPreference("model")) ? readPreference("model") : "hybrid";
    renderCatalog(movies);
    changeProfile();
  } catch {
    error.hidden = false;
    showNotice(get("selection-status"), "Las recomendaciones estarán disponibles cuando se cargue el catálogo.");
    get("catalog-count").textContent = "Catálogo no disponible por el momento.";
  } finally {
    get("retry-startup").disabled = false;
  }
}

function changeProfile() {
  state.profile = state.profiles.find((profile) => profile.id === get("profile-select").value);
  if (!state.profile) {
    showNotice(get("selection-status"), "No hay perfiles de demostración disponibles.");
    return;
  }
  savePreference("profile", state.profile.id);
  get("profile-avatar").textContent = state.profile.name.slice(0, 1).toUpperCase();
  get("hero-profile").textContent = `Para ${state.profile.name}`;
  get("hero-summary").textContent = state.profile.genres.length
    ? `Tus géneros preferidos son ${state.profile.genres.join(", ")}. Explora películas afines y descubre qué influye en cada sugerencia.`
    : "Descubre títulos seleccionados según tus gustos, tu historial y los perfiles con los que más coincides.";
  state.recommendations = [];
  state.history.clear();
  state.showingAll = false;
  renderRecommendations();
  renderHistory();
  loadRecommendations();
}

async function loadRecommendations() {
  if (!state.profile) return;
  state.recommendationRequest?.abort();
  state.recommendationRequest = new AbortController();
  const { signal } = state.recommendationRequest;
  const model = get("model-select").value;
  const params = new URLSearchParams({ profile: state.profile.id, model, limit: "12" });
  const status = get("selection-status");
  const grid = get("recommendation-grid");
  grid.setAttribute("aria-busy", "true");
  showNotice(status, "Cargando recomendaciones…");
  try {
    const { items, history } = await request(`/api/recommendations?${params}`, { signal });
    if (signal.aborted) return;
    state.recommendations = items;
    state.history = new Map(history.map((event) => [event.movieId, event]));
    get("selection-caption").textContent = `${modelNames[model]} · Abre una película para ver su explicación.`;
    showNotice(status, items.length ? "" : "Este perfil ya ha explorado todos los títulos disponibles.");
    renderRecommendations();
    renderHistory();
  } catch {
    if (signal.aborted) return;
    showNotice(status, "No se pudo cargar la selección del perfil.", loadRecommendations);
  } finally {
    if (!signal.aborted) grid.removeAttribute("aria-busy");
  }
}

function makePoster(node, movie, eager = false) {
  node.dataset.art = movie.art ?? "";
  delete node.dataset.imageKind;
  node.style.removeProperty("--poster-image");
  if (typeof movie.art === "string" && /^[a-z0-9-]+$/.test(movie.art)) {
    node.style.setProperty("--poster-image", `url('/assets/posters/${movie.art}.webp?v=catalogo-real')`);
  }
  node.replaceChildren(element("span", movie.genres[0] ?? "Película", "poster-label"), element("span", movie.title, "poster-title"));
  const artwork = state.movieImages[movie.id];
  if (!artwork) return;

  const image = document.createElement("img");
  image.className = "poster-image";
  image.alt = "";
  image.decoding = "async";
  image.loading = eager ? "eager" : "lazy";
  image.addEventListener("load", () => {
    if (node.contains(image)) {
      node.dataset.imageKind = ["Afiche", "Carátula"].includes(artwork.kind) ? "poster" : "photo";
    }
  }, { once: true });
  image.addEventListener("error", () => image.remove(), { once: true });
  node.prepend(image);
  image.src = artwork.url;
}

function movieCard(movie, recommendation) {
  const node = get("movie-card-template").content.firstElementChild.cloneNode(true);
  makePoster(node.querySelector(".poster-art"), movie);
  node.querySelector(".card-title").textContent = movie.title;
  node.querySelector(".card-meta").textContent = [movie.year, ...movie.genres.slice(0, 2)].join(" · ");
  if (recommendation) {
    const affinity = node.querySelector(".affinity");
    const score = percentRounded.format(recommendation.score);
    const kind = get("model-select").value === "popular" ? "popularidad" : "afinidad";
    affinity.textContent = score;
    affinity.title = `${score} de ${kind}`;
    affinity.setAttribute("aria-label", affinity.title);
    affinity.hidden = false;
  }
  node.addEventListener("click", () => openMovie(movie, recommendation));
  return node;
}

function renderRecommendations() {
  const grid = get("recommendation-grid");
  const more = get("more-recommendations");
  const initialCount = recommendationCount();
  const items = state.showingAll ? state.recommendations : state.recommendations.slice(0, initialCount);
  grid.replaceChildren(...items.map((item) => movieCard(item.movie, item)));
  more.hidden = state.recommendations.length <= initialCount;
  more.textContent = state.showingAll ? "Ver menos" : "Ver más recomendaciones";
  more.setAttribute("aria-expanded", String(state.showingAll));
  more.setAttribute("aria-controls", "recommendation-grid");
}

function recommendationCount() {
  if (mobileGrid.matches) return 4;
  if (tabletGrid.matches) return 6;
  return compactGrid.matches ? 4 : 5;
}

function renderHistory() {
  const list = get("history-list");
  const events = [...state.history.values()].slice(0, 6);
  if (!events.length) {
    list.replaceChildren(element("p", "Todavía no hay historial para este perfil.", "notice"));
    return;
  }
  const items = events.flatMap((event) => {
    const movie = state.moviesById.get(event.movieId);
    if (!movie) return [];
    const node = element("button", "", "history-entry");
    node.type = "button";
    const rating = `${number.format(event.rating)} de 5`;
    const summary = event.watchedMinutes > 0 ? `${rating} · ${number.format(event.watchedMinutes)} min vistos` : `${rating} · Calificación registrada`;
    node.append(element("span", movie.title), element("span", summary));
    node.addEventListener("click", () => openMovie(movie));
    return [node];
  });
  list.replaceChildren(...items);
}

function normalize(value) {
  return value.normalize("NFD").replace(/\p{Diacritic}/gu, "").toLocaleLowerCase("es").trim();
}

function renderCatalog(visible, cached = false) {
  get("catalog-count").textContent = visible.length === 1 ? "1 película" : `${visible.length} películas`;
  if (cached) get("catalog-count").append(" · Búsqueda local temporal");
  get("catalog-grid").replaceChildren(...visible.map((movie) => movieCard(movie)));
  if (!visible.length) {
    get("catalog-grid").append(element("p", "No se encontraron películas con esos filtros.", "notice"));
  }
}

function filterCatalog() {
  if (!state.movies.length) return;
  state.catalogRequest?.abort();
  clearTimeout(state.searchTimer);
  state.searchTimer = setTimeout(searchCatalog, 180);
}

async function searchCatalog() {
  state.catalogRequest = new AbortController();
  const { signal } = state.catalogRequest;
  const query = get("catalog-search").value.trim();
  const genre = get("genre-select").value;
  const grid = get("catalog-grid");
  grid.setAttribute("aria-busy", "true");
  try {
    const { movies } = await request(`/api/catalog?${new URLSearchParams({ q: query, genre })}`, { signal });
    if (!signal.aborted) renderCatalog(movies);
  } catch {
    if (signal.aborted) return;
    const term = normalize(query);
    const visible = state.movies.filter((movie) => (!genre || movie.genres.includes(genre)) && normalize(movie.title).includes(term));
    renderCatalog(visible, true);
  } finally {
    if (!signal.aborted) grid.removeAttribute("aria-busy");
  }
}

function openMovie(movie, recommendation) {
  state.dialogVersion++;
  state.dialogTrigger = document.activeElement;
  state.dialogMovie = movie;
  makePoster(get("dialog-poster"), movie, true);
  get("dialog-meta").textContent = [movie.year, `${movie.minutes} min`, ...movie.genres].join(" · ");
  get("dialog-title").textContent = movie.title;
  get("dialog-description").textContent = movie.description;
  const source = get("dialog-source");
  if (typeof movie.sourceUrl === "string" && movie.sourceUrl.startsWith("https://")) {
    source.href = movie.sourceUrl;
    source.hidden = false;
  } else {
    source.removeAttribute("href");
    source.hidden = true;
  }
  const artwork = state.movieImages[movie.id];
  const imageSource = get("dialog-image-source");
  imageSource.hidden = !artwork;
  if (artwork) {
    imageSource.href = artwork.source;
    imageSource.textContent = `${artwork.kind} · Fuente ↗`;
  } else {
    imageSource.removeAttribute("href");
  }
  const imageCredit = get("dialog-image-credit");
  const imageLicense = get("dialog-image-license");
  imageCredit.hidden = !artwork?.credit;
  get("dialog-image-author").textContent = artwork?.credit ?? "";
  imageLicense.hidden = !artwork?.license;
  if (artwork?.license) {
    imageLicense.href = artwork.license;
  } else {
    imageLicense.removeAttribute("href");
  }
  if (recommendation) {
    renderFilmExplanation(recommendation);
  } else {
    get("dialog-match").hidden = true;
  }
  updateStars(Math.round(state.history.get(movie.id)?.rating ?? 0));
  get("rating-status").textContent = state.history.has(movie.id)
    ? `Calificación actual de ${state.profile.name}.`
    : "";
  get("movie-dialog").showModal();
  get("dialog-close").focus();
  if (state.profile && !recommendation) loadFilmExplanation(movie);
}

function renderFilmExplanation(recommendation) {
  const reasons = get("dialog-reasons");
  const steps = get("dialog-path");
  const path = get("dialog-path-wrap");
  get("dialog-match").hidden = false;
  reasons.replaceChildren(...recommendation.reasons.map((reason) => element("li", reason)));
  steps.replaceChildren(...recommendation.path.map((step) => element("li", step)));
  path.hidden = !recommendation.path.length;
  path.open = false;
}

async function loadFilmExplanation(movie) {
  state.filmRequest?.abort();
  state.filmRequest = new AbortController();
  const { signal } = state.filmRequest;
  const profile = state.profile.id;
  const model = get("model-select").value;
  const params = new URLSearchParams({ profile, model, movie: movie.id });
  const reasons = get("dialog-reasons");
  get("dialog-match").hidden = false;
  get("dialog-path-wrap").hidden = true;
  reasons.replaceChildren(element("li", "Calculando la afinidad para este perfil…"));
  try {
    const result = await request(`/api/film?${params}`, { signal });
    if (signal.aborted) return;
    renderFilmExplanation(result);
    if (typeof result.rating === "number" && !state.selectedRating) {
      updateStars(Math.round(result.rating));
      get("rating-status").textContent = `Calificación actual de ${state.profile.name}.`;
    }
  } catch {
    if (!signal.aborted) reasons.replaceChildren(element("li", "La explicación no está disponible en este momento."));
  }
}

function updateStars(value) {
  state.selectedRating = value;
  const pending = state.ratingPending === state.dialogVersion;
  get("rating-stars").querySelectorAll("button").forEach((button) => {
    const rating = Number(button.dataset.rating);
    button.setAttribute("aria-pressed", String(rating === value));
    button.classList.toggle("is-filled", rating <= value);
    button.disabled = pending;
  });
  get("save-rating").disabled = pending || !value || !state.profile;
}

async function submitRating(event) {
  event.preventDefault();
  const { profile, dialogMovie, selectedRating, dialogVersion } = state;
  if (!profile || !dialogMovie || !selectedRating || state.ratingPending === dialogVersion) return;
  state.ratingPending = dialogVersion;
  updateStars(selectedRating);
  const status = get("rating-status");
  const isCurrent = () => state.dialogVersion === dialogVersion && get("movie-dialog").open;
  status.textContent = "Guardando…";
  try {
    const body = new URLSearchParams({ profile: profile.id, movie: dialogMovie.id, rating: String(selectedRating) });
    const result = await request("/api/rating", { method: "POST", body });
    if (!result.ok) throw new Error("Calificación rechazada");
    if (isCurrent()) status.textContent = "Calificación guardada. Actualizamos tu selección.";
    state.tree = null;
    loadRecommendations();
  } catch {
    if (isCurrent()) status.textContent = "No se pudo guardar la calificación. Vuelve a intentarlo.";
  } finally {
    if (state.ratingPending === dialogVersion) state.ratingPending = null;
    if (isCurrent()) updateStars(state.selectedRating);
  }
}

function showStats(container, values) {
  container.replaceChildren(...values.map(([label, value]) => {
    const block = document.createElement("div");
    block.append(element("dt", label), element("dd", value == null ? "—" : number.format(value)));
    return block;
  }));
}

function formatOrDash(value, formatter, suffix = "") {
  return typeof value === "number" && Number.isFinite(value) ? `${formatter.format(value)}${suffix}` : "—";
}

async function loadEvaluation() {
  if (state.evaluation || state.evaluationPending) return;
  state.evaluationPending = true;
  const status = get("eval-status");
  showNotice(status, "Cargando evaluación…");
  try {
    const data = await request("/api/evaluation");
    state.evaluation = data;
    get("evaluation-method").textContent = data.method;
    showStats(get("evaluation-stats"), [["Particiones", data.folds], ["Perfiles evaluados", data.profiles], ["Interacciones", data.events], ["Títulos por lista (K)", data.k]]);
    get("precision-heading").textContent = `Precisión@${data.k}`;
    get("recall-heading").textContent = `Exhaustividad@${data.k}`;
    get("ndcg-heading").textContent = `NDCG@${data.k}`;
    get("evaluation-rows").replaceChildren(...data.rows.map((row) => {
      const tr = document.createElement("tr");
      tr.dataset.model = row.model;
      const th = element("th", modelNames[row.model] ?? row.model);
      th.scope = "row";
      const values = [formatOrDash(row.precision, percent), formatOrDash(row.recall, percent), formatOrDash(row.ndcg, exact), formatOrDash(row.satisfaction, exact, "/5"), formatOrDash(row.watchMinutes, exact), formatOrDash(row.latencyMs, exact, " ms")];
      tr.append(th, ...values.map((value) => element("td", value)));
      return tr;
    }));
    get("evaluation-notes").replaceChildren(...data.notes.map((note) => element("li", note)));
    get("evaluation-content").hidden = false;
    status.hidden = true;
  } catch {
    state.evaluation = null;
    showNotice(status, "No se pudo cargar la evaluación.", loadEvaluation);
  } finally {
    state.evaluationPending = false;
  }
}

function treeNode(node, level = 0) {
  const hasBranches = Boolean(node.left || node.right);
  const note = `${number.format(node.samples)} muestras · ${percent.format(node.probability)} de probabilidad`;
  if (!hasBranches) {
    const leaf = element("div", node.label, "tree-leaf");
    leaf.append(element("span", note, "tree-node-meta"));
    return leaf;
  }
  const details = document.createElement("details");
  details.open = level === 0;
  const summary = element("summary", node.label);
  summary.append(element("span", note, "tree-node-meta"));
  const branches = element("div", "", "tree-children");
  for (const [label, child] of [["Sí · rama izquierda", node.left], ["No · rama derecha", node.right]]) {
    if (!child) continue;
    const branch = document.createElement("div");
    branch.append(element("p", label, "branch-label"), treeNode(child, level + 1));
    branches.append(branch);
  }
  details.append(summary, branches);
  return details;
}

function renderTraversal() {
  if (!state.tree) return;
  const order = get("traversal-select").value;
  get("traversal-description").textContent = traversalText[order];
  get("tree-traversal").replaceChildren(...state.tree[order].map((label) => element("li", label)));
}

async function loadTree() {
  if (state.tree || state.treePending) return;
  state.treePending = true;
  const status = get("tree-status");
  showNotice(status, "Cargando árbol…");
  try {
    const data = await request("/api/tree");
    state.tree = data;
    const root = get("tree-root");
    showStats(get("tree-stats"), [["Profundidad", data.depth], ["Nodos", data.nodes], ["Ejemplos de entrenamiento", data.examples]]);
    const features = get("tree-features");
    const names = Array.isArray(data.features) ? data.features.map((feature) => typeof feature === "string" ? feature : feature.name ?? feature.label).filter(Boolean) : Object.keys(data.features ?? {});
    features.textContent = names.length ? `Variables del árbol: ${names.join(", ")}.` : "";
    root.replaceChildren(data.root ? treeNode(data.root) : element("p", "Árbol sin ramas entrenadas.", "notice"));
    renderTraversal();
    get("tree-content").hidden = false;
    status.hidden = true;
  } catch {
    state.tree = null;
    showNotice(status, "No se pudo cargar el árbol de decisión.", loadTree);
  } finally {
    state.treePending = false;
  }
}

get("profile-select").addEventListener("change", changeProfile);
get("model-select").addEventListener("change", (event) => {
  savePreference("model", event.target.value);
  state.showingAll = false;
  state.recommendations = [];
  renderRecommendations();
  loadRecommendations();
});
get("retry-startup").addEventListener("click", loadCatalog);
get("hero-film").addEventListener("click", () => openMovie(state.moviesById.get(featuredFilm)));
get("more-recommendations").addEventListener("click", () => {
  state.showingAll = !state.showingAll;
  renderRecommendations();
  if (state.showingAll) get("recommendation-grid").children[recommendationCount()]?.focus();
});
[compactGrid, tabletGrid, mobileGrid].forEach((query) => query.addEventListener("change", renderRecommendations));
get("genre-select").addEventListener("change", filterCatalog);
get("catalog-search").addEventListener("input", filterCatalog);
get("traversal-select").addEventListener("change", renderTraversal);
get("dialog-close").addEventListener("click", () => get("movie-dialog").close());
get("movie-dialog").addEventListener("close", () => {
  state.filmRequest?.abort();
  if (!state.dialogTrigger?.isConnected) {
    const fallback = get("view-catalogo").hidden ? get("seleccion") : get("catalog-title");
    fallback.focus({ preventScroll: true });
  }
});
get("rating-stars").addEventListener("click", (event) => {
  const star = event.target.closest("button[data-rating]");
  if (star) updateStars(Number(star.dataset.rating));
});
get("rating-form").addEventListener("submit", submitRating);
window.addEventListener("hashchange", navigate);
navigate();
loadCatalog();

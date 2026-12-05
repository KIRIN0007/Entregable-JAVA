package streamflix;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.RecordComponent;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class App {
    private static final Set<String> MODELS = Set.of("popular", "content", "collaborative", "tree", "hybrid");
    private static final String DEMO_COOKIE = "streamflix_demo";
    private static final int DEMO_SESSION_LIMIT = 64;
    private static final int DEMO_COOKIE_MAX_AGE = 2 * 60 * 60;
    private final Data data;
    private final Map<String, Data.Movie> movies;
    private final Map<String, Data.Profile> profiles;
    private final List<Data.Movie> catalog;
    private final List<String> genres;
    private final List<Data.Event> seedHistory;
    private final List<Data.Event> training;
    private final Path ratingsFile;
    private final boolean publicDemo;
    private final Map<String, DemoSession> demoSessions = new LinkedHashMap<>(16, 0.75f, true);
    private volatile Snapshot snapshot;
    private volatile Map<String, Object> evaluation;

    private record Key(String profile, String movie) {}

    private record Snapshot(Map<Key, Data.Event> feedback, List<Data.Event> history, Engine engine) {}

    private record DemoSession(Snapshot snapshot, long expiresAt) {}

    private App(Data data, Path ratingsFile, boolean publicDemo) throws IOException {
        this.data = data;
        this.ratingsFile = ratingsFile;
        this.publicDemo = publicDemo;
        movies = data.movies().stream().collect(Collectors.toUnmodifiableMap(Data.Movie::id, Function.identity()));
        profiles = data.demoProfiles().stream()
                .collect(Collectors.toUnmodifiableMap(Data.Profile::id, Function.identity()));
        catalog = data.movies().stream().sorted(Comparator.comparing(movie -> normalize(movie.title()))).toList();
        genres = catalog.stream().flatMap(movie -> movie.genres().stream()).distinct()
                .sorted(Comparator.comparing(App::normalize)).toList();
        seedHistory = data.events().stream().filter(Data.Event::early).toList();
        training = data.events().stream().filter(event -> !event.early()).toList();
        snapshot = makeSnapshot(publicDemo ? Map.of() : readRatings());
    }

    public static void main(String[] args) throws IOException {
        String portOption = System.getenv("PORT");
        String host = "127.0.0.1";
        boolean open = false;
        boolean publicDemo = false;
        Path localData = Path.of("streamflix-runtime");
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> portOption = optionValue(args, ++i);
                case "--host" -> host = optionValue(args, ++i);
                case "--data" -> localData = Path.of(optionValue(args, ++i));
                case "--open" -> open = true;
                case "--public-demo" -> publicDemo = true;
                case "--help" -> {
                    System.out.println("StreamFlix [--host 127.0.0.1] [--port 8787] [--data carpeta] [--open] [--public-demo]");
                    return;
                }
                default -> throw new IllegalArgumentException("Opción desconocida: " + args[i]);
            }
        }
        int port = portOption == null || portOption.isBlank() ? 8787 : Integer.parseInt(portOption.strip());
        InetSocketAddress binding = new InetSocketAddress(host, port);
        if (binding.isUnresolved()) {
            throw new IllegalArgumentException("No se pudo resolver la dirección " + host);
        }
        App app = new App(Data.load(), localData.resolve("ratings.csv"), publicDemo);
        HttpServer server = HttpServer.create(binding, 0);
        server.createContext("/", app::handle);
        ExecutorService executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(2);
            executor.shutdown();
        }, "streamflix-shutdown"));
        String listenHost = binding.getAddress().getHostAddress();
        if (listenHost.contains(":")) {
            listenHost = "[" + listenHost + "]";
        }
        URI address = URI.create("http://" + listenHost + ":" + server.getAddress().getPort() + "/");
        System.out.println("StreamFlix está listo en " + address);
        System.out.println("Presiona Ctrl+C para salir.");
        if (open && binding.getAddress().isLoopbackAddress()
                && Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            try {
                Desktop.getDesktop().browse(address);
            } catch (IOException ignored) {
                System.out.println("Abre la dirección anterior en tu navegador.");
            }
        }
    }

    private static String optionValue(String[] args, int index) {
        if (index == args.length || args[index].isBlank() || args[index].startsWith("--")) {
            throw new IllegalArgumentException("Falta un valor para " + args[index - 1]);
        }
        return args[index];
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                String path = exchange.getRequestURI().getPath();
                String method = exchange.getRequestMethod();
                if (path.equals("/api/rating")) {
                    if (!method.equals("POST")) {
                        exchange.getResponseHeaders().set("Allow", "POST");
                        json(exchange, 405, Map.of("error", "Usa POST para guardar una calificación."));
                        return;
                    }
                    String type = exchange.getRequestHeaders().getFirst("Content-Type");
                    if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/x-www-form-urlencoded")) {
                        json(exchange, 415, Map.of("error", "Envía la calificación como formulario."));
                        return;
                    }
                    byte[] body = exchange.getRequestBody().readNBytes(1025);
                    if (body.length > 1024) {
                        json(exchange, 413, Map.of("error", "La solicitud excede el tamaño permitido."));
                        return;
                    }
                    Map<String, String> input = parseForm(new String(body, StandardCharsets.UTF_8));
                    if (!input.containsKey("profile")) {
                        throw new IllegalArgumentException("Selecciona un perfil para calificar la película.");
                    }
                    Data.Profile profile = requireProfile(input);
                    Data.Movie movie = requireMovie(input);
                    int rating = requireNumber(input.get("rating"), 1, 5, "Calificación");
                    Key key = new Key(profile.id(), movie.id());
                    if (publicDemo) {
                        saveDemoRating(exchange, key, rating);
                    } else {
                        saveRating(key, rating);
                    }
                    json(exchange, 200, Map.of("ok", true));
                    return;
                }
                if (!method.equals("GET") && !method.equals("HEAD")) {
                    exchange.getResponseHeaders().set("Allow", "GET, HEAD");
                    json(exchange, 405, Map.of("error", "Usa GET o HEAD para esta solicitud."));
                    return;
                }
                if (!path.startsWith("/api/")) {
                    staticFile(exchange, path);
                    return;
                }
                Map<String, String> query = parseForm(exchange.getRequestURI().getRawQuery());
                Object result = switch (path) {
                    case "/api/health" -> Map.of("status", "ok", "movies", movies.size(), "profiles", profiles.size());
                    case "/api/catalog" -> getCatalog(query);
                    case "/api/recommendations" -> getRecommendations(query, requestSnapshot(exchange));
                    case "/api/film" -> getFilm(query, requestSnapshot(exchange));
                    case "/api/tree" -> requestSnapshot(exchange).engine().explainTree();
                    case "/api/evaluation" -> getEvaluation();
                    default -> null;
                };
                if (result == null) {
                    json(exchange, 404, Map.of("error", "Ruta desconocida."));
                } else {
                    json(exchange, 200, result);
                }
            } catch (IllegalArgumentException ex) {
                json(exchange, 400, Map.of("error", ex.getMessage()));
            } catch (UncheckedIOException ex) {
                System.err.println(ex.getMessage());
                json(exchange, 500, Map.of("error", "No se pudo guardar la calificación."));
            } catch (RuntimeException ex) {
                ex.printStackTrace(System.err);
                json(exchange, 500, Map.of("error", "StreamFlix no pudo completar la solicitud."));
            }
        }
    }

    private Map<String, Object> getCatalog(Map<String, String> query) {
        List<Data.Movie> matches = new ArrayList<>();
        search(normalize(query.getOrDefault("q", "").strip()), query.getOrDefault("genre", ""),
                0, catalog.size(), matches);
        return Map.of("movies", matches, "profiles", data.demoProfiles(), "genres", genres);
    }

    private void search(String query, String genre, int from, int to, List<Data.Movie> matches) {
        if (from >= to) {
            return;
        }
        int middle = from + (to - from) / 2;
        search(query, genre, from, middle, matches);
        Data.Movie movie = catalog.get(middle);
        if ((query.isEmpty() || normalize(movie.title()).contains(query))
                && (genre.isEmpty() || movie.genres().contains(genre))) {
            matches.add(movie);
        }
        search(query, genre, middle + 1, to, matches);
    }

    private Map<String, Object> getRecommendations(Map<String, String> input, Snapshot current) {
        Data.Profile profile = requireProfile(input);
        String model = requireModel(input);
        int limit = requireNumber(input.getOrDefault("limit", "12"), 1, 24, "Cantidad");
        Set<String> watched = current.history().stream().filter(event -> event.userId().equals(profile.id()))
                .map(Data.Event::movieId).collect(Collectors.toSet());
        List<Data.Movie> candidates = data.movies().stream().filter(movie -> !watched.contains(movie.id())).toList();
        List<Engine.Result> items = current.engine().rank(profile, candidates, model);
        List<Data.Event> history = new ArrayList<>(current.history().stream()
                .filter(event -> event.userId().equals(profile.id())).toList());
        Collections.reverse(history);
        return Map.of("profile", profile, "model", model, "history", history,
                "items", items.subList(0, Math.min(limit, items.size())));
    }

    private Map<String, Object> getFilm(Map<String, String> query, Snapshot current) {
        Data.Profile profile = requireProfile(query);
        Data.Movie movie = requireMovie(query);
        String model = requireModel(query);
        Data.Event known = current.history().stream()
                .filter(event -> event.userId().equals(profile.id()) && event.movieId().equals(movie.id()))
                .findFirst().orElse(null);
        Engine.Result item = current.engine().rank(profile, List.of(movie), model).get(0);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("movie", item.movie());
        result.put("score", item.score());
        result.put("content", item.content());
        result.put("collaborative", item.collaborative());
        result.put("tree", item.tree());
        result.put("reasons", item.reasons());
        result.put("path", item.path());
        result.put("rating", known == null ? null : known.rating());
        return result;
    }

    private Map<String, Object> getEvaluation() {
        Map<String, Object> cached = evaluation;
        if (cached == null) {
            synchronized (this) {
                if (evaluation == null) {
                    evaluation = Evaluation.evaluate(data);
                }
                cached = evaluation;
            }
        }
        return cached;
    }

    private Data.Profile requireProfile(Map<String, String> input) {
        Data.Profile profile = profiles.get(input.getOrDefault("profile", "valeria"));
        if (profile == null) {
            throw new IllegalArgumentException("Perfil de demostración desconocido.");
        }
        return profile;
    }

    private Data.Movie requireMovie(Map<String, String> input) {
        Data.Movie movie = movies.get(input.getOrDefault("movie", ""));
        if (movie == null) {
            throw new IllegalArgumentException("Película desconocida.");
        }
        return movie;
    }

    private static String requireModel(Map<String, String> input) {
        String model = input.getOrDefault("model", "hybrid");
        if (!MODELS.contains(model)) {
            throw new IllegalArgumentException("Modelo de recomendación desconocido.");
        }
        return model;
    }

    private static int requireNumber(String value, int min, int max, String label) {
        if (value != null && value.matches("[0-9]{1,3}")) {
            int number = Integer.parseInt(value);
            if (number >= min && number <= max) {
                return number;
            }
        }
        throw new IllegalArgumentException(label + " debe estar entre " + min + " y " + max + ".");
    }

    private Map<Key, Data.Event> readRatings() throws IOException {
        Map<Key, Data.Event> result = new LinkedHashMap<>();
        if (!Files.exists(ratingsFile)) {
            return result;
        }
        for (String line : Files.readAllLines(ratingsFile, StandardCharsets.UTF_8)) {
            String[] values = line.split(",", -1);
            if (values.length != 3 || !profiles.containsKey(values[0]) || !Data.isMovieId(values[1])
                    || !values[2].matches("[1-5]")) {
                throw new IOException("Registro inválido en " + ratingsFile.toAbsolutePath());
            }
            if (!movies.containsKey(values[1])) {
                continue;
            }
            Key key = new Key(values[0], values[1]);
            result.put(key, ratingEvent(key, Integer.parseInt(values[2])));
        }
        return result;
    }

    private Data.Event ratingEvent(Key key, int rating) {
        int minutes = seedHistory.stream()
                .filter(event -> event.userId().equals(key.profile()) && event.movieId().equals(key.movie()))
                .mapToInt(Data.Event::watchedMinutes).findFirst().orElse(0);
        return new Data.Event(key.profile(), key.movie(), rating, minutes, true);
    }

    private Snapshot makeSnapshot(Map<Key, Data.Event> feedback) {
        List<Data.Event> history = new ArrayList<>();
        seedHistory.stream().filter(event -> !feedback.containsKey(new Key(event.userId(), event.movieId())))
                .forEach(history::add);
        history.addAll(feedback.values());
        List<Data.Event> examples = training.stream()
                .filter(event -> !feedback.containsKey(new Key(event.userId(), event.movieId()))).toList();
        Map<Key, Data.Event> saved = Collections.unmodifiableMap(new LinkedHashMap<>(feedback));
        return new Snapshot(saved, List.copyOf(history), new Engine(data, history, examples));
    }

    private Map<Key, Data.Event> withRating(Snapshot current, Key key, int rating) {
        Map<Key, Data.Event> feedback = new LinkedHashMap<>(current.feedback());
        feedback.remove(key);
        feedback.put(key, ratingEvent(key, rating));
        return feedback;
    }

    private Snapshot requestSnapshot(HttpExchange exchange) {
        if (!publicDemo) {
            return snapshot;
        }
        String id = sessionId(exchange);
        if (id == null) {
            return snapshot;
        }
        synchronized (demoSessions) {
            DemoSession session = demoSessions.get(id);
            if (session == null) {
                return snapshot;
            }
            if (session.expiresAt() <= System.currentTimeMillis()) {
                demoSessions.remove(id);
                return snapshot;
            }
            return session.snapshot();
        }
    }

    private void saveDemoRating(HttpExchange exchange, Key key, int rating) {
        String id = sessionId(exchange);
        synchronized (demoSessions) {
            long now = System.currentTimeMillis();
            demoSessions.values().removeIf(session -> session.expiresAt() <= now);
            DemoSession session = demoSessions.get(id);
            Snapshot current = session == null ? snapshot : session.snapshot();
            Snapshot next = makeSnapshot(withRating(current, key, rating));
            if (session == null) {
                if (demoSessions.size() >= DEMO_SESSION_LIMIT) {
                    demoSessions.remove(demoSessions.keySet().iterator().next());
                }
                id = UUID.randomUUID().toString();
            }
            demoSessions.put(id, new DemoSession(next, now + DEMO_COOKIE_MAX_AGE * 1000L));
        }
        String protocol = exchange.getRequestHeaders().getFirst("X-Forwarded-Proto");
        String secure = "https".equalsIgnoreCase(protocol) ? "; Secure" : "";
        exchange.getResponseHeaders().add("Set-Cookie", DEMO_COOKIE + "=" + id + "; Path=/; Max-Age="
                + DEMO_COOKIE_MAX_AGE + "; HttpOnly; SameSite=Lax" + secure);
    }

    private static String sessionId(HttpExchange exchange) {
        String prefix = DEMO_COOKIE + "=";
        for (String header : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
            for (String part : header.split(";")) {
                String cookie = part.strip();
                if (cookie.startsWith(prefix) && cookie.length() == prefix.length() + 36) {
                    return cookie.substring(prefix.length());
                }
            }
        }
        return null;
    }

    private synchronized void saveRating(Key key, int rating) {
        Map<Key, Data.Event> feedback = withRating(snapshot, key, rating);
        Snapshot next = makeSnapshot(feedback);
        Path folder = ratingsFile.toAbsolutePath().getParent();
        try {
            Files.createDirectories(folder);
            Path staging = Files.createTempFile(folder, "ratings-", ".csv");
            try {
                List<String> rows = feedback.values().stream()
                        .map(event -> event.userId() + "," + event.movieId() + "," + (int) event.rating()).toList();
                Files.write(staging, rows, StandardCharsets.UTF_8);
                try {
                    Files.move(staging, ratingsFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(staging, ratingsFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(staging);
            }
            snapshot = next;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static Map<String, String> parseForm(String form) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (form != null && !form.isBlank()) {
            for (String pair : form.split("&")) {
                String[] pieces = pair.split("=", 2);
                fields.put(URLDecoder.decode(pieces[0], StandardCharsets.UTF_8),
                        pieces.length > 1 ? URLDecoder.decode(pieces[1], StandardCharsets.UTF_8) : "");
            }
        }
        return fields;
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
    }

    private static void staticFile(HttpExchange exchange, String requested) throws IOException {
        String path = requested.equals("/") ? "/index.html" : requested;
        if (!path.matches("/(index\\.html|[a-zA-Z0-9._-]+\\.(css|js|ico)|assets/[a-zA-Z0-9/_.-]+)")
                || path.contains("..")) {
            json(exchange, 404, Map.of("error", "Archivo desconocido."));
            return;
        }
        try (InputStream content = App.class.getResourceAsStream("/web" + path)) {
            if (content == null) {
                json(exchange, 404, Map.of("error", "Archivo desconocido."));
                return;
            }
            String type = switch (path.substring(path.lastIndexOf('.') + 1)) {
                case "html" -> "text/html; charset=utf-8";
                case "css" -> "text/css; charset=utf-8";
                case "js" -> "text/javascript; charset=utf-8";
                case "json" -> "application/json; charset=utf-8";
                case "svg" -> "image/svg+xml";
                case "webp" -> "image/webp";
                case "png" -> "image/png";
                case "ico" -> "image/x-icon";
                default -> "application/octet-stream";
            };
            boolean cacheable = path.startsWith("/assets/") && !path.endsWith(".json");
            send(exchange, 200, type, content.readAllBytes(), cacheable ? "public, max-age=3600" : "no-cache");
        }
    }

    private static void json(HttpExchange exchange, int status, Object value) throws IOException {
        send(exchange, status, "application/json; charset=utf-8",
                Json.encode(value).getBytes(StandardCharsets.UTF_8), "no-store");
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body, String cache) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("Cache-Control", cache);
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        if (exchange.getRequestMethod().equals("HEAD")) {
            exchange.getResponseHeaders().set("Content-Length", Integer.toString(body.length));
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    private static final class Json {
        private static String encode(Object value) {
            if (value == null) {
                return "null";
            }
            if (value instanceof String string) {
                return quote(string);
            }
            if (value instanceof Number || value instanceof Boolean) {
                return value.toString();
            }
            if (value instanceof Map<?, ?> map) {
                return map.entrySet().stream().map(entry -> quote(entry.getKey().toString()) + ":" + encode(entry.getValue()))
                        .collect(Collectors.joining(",", "{", "}"));
            }
            if (value instanceof Iterable<?> values) {
                List<String> items = new ArrayList<>();
                values.forEach(item -> items.add(encode(item)));
                return "[" + String.join(",", items) + "]";
            }
            if (value instanceof Record row) {
                Map<String, Object> fields = new LinkedHashMap<>();
                try {
                    for (RecordComponent component : row.getClass().getRecordComponents()) {
                        fields.put(component.getName(), component.getAccessor().invoke(row));
                    }
                } catch (ReflectiveOperationException ex) {
                    throw new IllegalStateException("No se pudo leer el registro para JSON.", ex);
                }
                return encode(fields);
            }
            throw new IllegalArgumentException("Tipo JSON no reconocido: " + value.getClass());
        }

        private static String quote(String text) {
            StringBuilder quoted = new StringBuilder("\"");
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                switch (ch) {
                    case '"' -> quoted.append("\\\"");
                    case '\\' -> quoted.append("\\\\");
                    case '\n' -> quoted.append("\\n");
                    case '\r' -> quoted.append("\\r");
                    case '\t' -> quoted.append("\\t");
                    default -> {
                        if (ch < 32) {
                            quoted.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                        } else {
                            quoted.append(ch);
                        }
                    }
                }
            }
            return quoted.append('"').toString();
        }
    }
}

package streamflix;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class Engine {
    private static final double DEFAULT_SCORE = 0.55;
    private static final double POSITIVE_RATING = 4.0;
    private static final int MAX_DEPTH = 5;
    private static final int MAX_NEIGHBORS = 12;
    private static final double MIN_GAIN = 0.003;
    private static final Set<String> MODELS = Set.of("popular", "content", "collaborative", "tree", "hybrid");

    private final Data data;
    private final Map<String, Data.Movie> movies = new HashMap<>();
    private final Map<String, Map<String, Data.Event>> historyByUser = new LinkedHashMap<>();
    private final Map<String, Double> popularity = new HashMap<>();
    private final Map<String, Viewer> viewers = new HashMap<>();
    private final double catalogAverage;
    private final Node root;
    private final int trainingExamples;

    Engine(Data data, List<Data.Event> history, List<Data.Event> training) {
        this.data = data;
        data.movies().forEach(movie -> movies.put(movie.id(), movie));
        for (Data.Event event : history) {
            if (movies.containsKey(event.movieId())) {
                historyByUser.computeIfAbsent(event.userId(), id -> new LinkedHashMap<>())
                        .put(event.movieId(), event);
            }
        }

        Map<String, Totals> itemRatings = new HashMap<>();
        Totals allRatings = new Totals();
        for (Map<String, Data.Event> events : historyByUser.values()) {
            for (Data.Event event : events.values()) {
                double score = ratingScore(event.rating());
                itemRatings.computeIfAbsent(event.movieId(), id -> new Totals()).add(score);
                allRatings.add(score);
            }
        }
        catalogAverage = allRatings.smoothed(DEFAULT_SCORE, 1);
        itemRatings.forEach((id, totals) -> popularity.put(id, totals.smoothed(catalogAverage, 6)));

        Map<String, Data.Profile> profiles = new HashMap<>();
        for (Data.Profile profile : data.profiles()) {
            profiles.put(profile.id(), profile);
            viewers.put(profile.id(), buildViewer(profile));
        }

        // Training interactions supply labels only. All inputs come from the separate history snapshot.
        List<Example> examples = new ArrayList<>();
        for (Data.Event event : training) {
            Data.Movie movie = movies.get(event.movieId());
            Data.Profile profile = profiles.get(event.userId());
            if (movie != null && profile != null && !viewers.get(profile.id()).watched().containsKey(movie.id())) {
                examples.add(new Example(features(viewers.get(profile.id()), movie), event.rating() >= POSITIVE_RATING));
            }
        }
        trainingExamples = examples.size();
        int minLeaf = Math.max(2, Math.min(16, trainingExamples / 35));
        root = train(examples, minLeaf, 0, "1");
    }

    List<Result> recommend(Data.Profile profile, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        Map<String, Data.Event> watched = historyByUser.getOrDefault(profile.id(), Map.of());
        List<Data.Movie> candidates = data.movies().stream()
                .filter(movie -> !watched.containsKey(movie.id()))
                .toList();
        return rank(profile, candidates, "hybrid").stream().limit(limit).toList();
    }

    List<Result> rank(Data.Profile profile, List<Data.Movie> candidates, String model) {
        if (!MODELS.contains(model)) {
            throw new IllegalArgumentException("Modelo de recomendación desconocido: " + model);
        }
        Viewer viewer = viewers.get(profile.id());
        if (viewer == null || !viewer.profile().equals(profile)) {
            viewer = buildViewer(profile);
        }
        List<Result> results = new ArrayList<>();
        for (Data.Movie movie : candidates) {
            Features inputs = features(viewer, movie);
            List<String> path = new ArrayList<>();
            double tree = predict(root, inputs, path);
            double score = switch (model) {
                case "popular" -> inputs.popularity();
                case "content" -> inputs.content();
                case "collaborative" -> inputs.collaborative();
                case "tree" -> tree;
                default -> hybrid(viewer, inputs, tree);
            };
            results.add(new Result(movie, score, inputs.content(), inputs.collaborative(), tree,
                    reasons(viewer, movie, inputs, model), List.copyOf(path)));
        }
        results.sort(Comparator.comparingDouble(Result::score).reversed()
                .thenComparing(result -> result.movie().title())
                .thenComparing(result -> result.movie().id()));
        return List.copyOf(results);
    }

    Map<String, Object> explainTree() {
        List<String> preorder = new ArrayList<>();
        List<String> inorder = new ArrayList<>();
        List<String> postorder = new ArrayList<>();
        traverse(root, preorder, inorder, postorder);
        Map<String, Object> tree = new LinkedHashMap<>();
        tree.put("root", describe(root));
        tree.put("depth", depth(root));
        tree.put("nodes", preorder.size());
        tree.put("examples", trainingExamples);
        tree.put("features", List.of(Factor.values()).stream().map(factor -> factor.label).toList());
        tree.put("preorder", preorder);
        tree.put("inorder", inorder);
        tree.put("postorder", postorder);
        tree.put("criterion", "Entropía y ganancia de información");
        tree.put("positiveRating", POSITIVE_RATING);
        return tree;
    }

    private Viewer buildViewer(Data.Profile profile) {
        Map<String, Data.Event> watched = historyByUser.getOrDefault(profile.id(), Map.of());
        Map<String, Totals> genres = new HashMap<>();
        Totals preferredMinutes = new Totals();
        for (Data.Event event : watched.values()) {
            Data.Movie movie = movies.get(event.movieId());
            double completion = clamp((double) event.watchedMinutes() / movie.minutes());
            double utility = 0.88 * ratingScore(event.rating()) + 0.12 * completion;
            for (String genre : movie.genres()) {
                genres.computeIfAbsent(genre, name -> new Totals()).add(utility);
            }
            if (event.rating() >= POSITIVE_RATING) {
                preferredMinutes.add(movie.minutes());
            }
        }

        List<Neighbor> neighbors = new ArrayList<>();
        for (var entry : historyByUser.entrySet()) {
            if (!entry.getKey().equals(profile.id())) {
                double similarity = similarity(watched, entry.getValue());
                if (similarity > 0) {
                    neighbors.add(new Neighbor(entry.getKey(), entry.getValue(), similarity));
                }
            }
        }
        neighbors.sort(Comparator.comparingDouble(Neighbor::similarity).reversed().thenComparing(Neighbor::id));
        return new Viewer(profile, watched, genres, preferredMinutes.smoothed(0, 0),
                neighbors.stream().limit(MAX_NEIGHBORS).toList());
    }

    private static double similarity(Map<String, Data.Event> watched, Map<String, Data.Event> neighbor) {
        int overlap = 0;
        double dot = 0;
        double viewerNorm = 0;
        double neighborNorm = 0;
        for (var entry : watched.entrySet()) {
            Data.Event other = neighbor.get(entry.getKey());
            if (other != null) {
                double viewerRating = entry.getValue().rating() - 3.0;
                double neighborRating = other.rating() - 3.0;
                dot += viewerRating * neighborRating;
                viewerNorm += viewerRating * viewerRating;
                neighborNorm += neighborRating * neighborRating;
                overlap++;
            }
        }
        if (overlap < 2 || dot <= 0 || viewerNorm == 0 || neighborNorm == 0) {
            return 0;
        }
        // Shrink very small overlaps even when their centered cosine is high.
        return dot / Math.sqrt(viewerNorm * neighborNorm) * overlap / (overlap + 4.0);
    }

    private Features features(Viewer viewer, Data.Movie movie) {
        double genre = movie.genres().stream()
                .mapToDouble(name -> affinity(viewer, name))
                .average().orElse(DEFAULT_SCORE);
        double duration = viewer.preferredMinutes() == 0 ? 0.5
                : clamp(1 - Math.abs(movie.minutes() - viewer.preferredMinutes()) / 85.0);
        double popular = popularity.getOrDefault(movie.id(), catalogAverage);
        double weightedRatings = 0;
        double weight = 0;
        int neighborCount = 0;
        for (Neighbor neighbor : viewer.neighbors()) {
            Data.Event event = neighbor.events().get(movie.id());
            if (event != null) {
                weightedRatings += neighbor.similarity() * ratingScore(event.rating());
                weight += neighbor.similarity();
                neighborCount++;
            }
        }
        double collaborative = (weightedRatings + 0.35 * popular) / (weight + 0.35);
        return new Features(0.88 * genre + 0.12 * duration, collaborative, popular, duration, neighborCount);
    }

    private static double affinity(Viewer viewer, String genre) {
        double prior = viewer.profile().genres().contains(genre) ? 0.84
                : viewer.profile().genres().isEmpty() ? DEFAULT_SCORE : 0.44;
        Totals preference = viewer.genres().get(genre);
        return preference == null ? prior : preference.smoothed(prior, 2);
    }

    private static double hybrid(Viewer viewer, Features features, double tree) {
        if (viewer.watched().isEmpty()) {
            if (viewer.profile().genres().isEmpty()) {
                return features.popularity();
            }
            return 0.72 * features.content() + 0.28 * features.popularity();
        }
        if (features.neighborCount() == 0) {
            return 0.54 * tree + 0.38 * features.content() + 0.08 * features.popularity();
        }
        return 0.48 * tree + 0.31 * features.content() + 0.17 * features.collaborative()
                + 0.04 * features.popularity();
    }

    private static List<String> reasons(Viewer viewer, Data.Movie movie, Features features, String model) {
        if (model.equals("popular")) {
            return List.of("Popularidad global según las calificaciones del catálogo.");
        }
        if (model.equals("hybrid") && viewer.watched().isEmpty() && viewer.profile().genres().isEmpty()) {
            return List.of("Sugerencia por popularidad mientras este perfil reúne un historial propio.");
        }
        List<String> reasons = new ArrayList<>();
        List<String> chosen = movie.genres().stream().filter(viewer.profile().genres()::contains).toList();
        if (!chosen.isEmpty()) {
            reasons.add("Coincide con tus géneros preferidos (" + String.join(", ", chosen) + ").");
        } else if (!viewer.watched().isEmpty()) {
            String closest = movie.genres().stream()
                    .max(Comparator.comparingDouble(genre -> affinity(viewer, genre))).orElse(null);
            if (closest != null && viewer.genres().containsKey(closest) && affinity(viewer, closest) >= 0.60) {
                reasons.add("Tu historial muestra afinidad con " + closest + ".");
            }
        }
        if (features.neighborCount() > 0) {
            String count = features.neighborCount() == 1 ? "1 perfil con gustos similares valoró esta película."
                    : features.neighborCount() + " perfiles con gustos similares valoraron esta película.";
            reasons.add(count);
        }
        if (viewer.preferredMinutes() > 0 && features.durationFit() >= 0.82) {
            reasons.add("Su duración se acerca a la de las películas que mejor calificaste.");
        }
        if (reasons.isEmpty()) {
            reasons.add("Afinidad por contenido de " + percent(features.content())
                    + " y popularidad global de " + percent(features.popularity()) + ".");
        }
        return List.copyOf(reasons);
    }

    private static Node train(List<Example> examples, int minLeaf, int level, String id) {
        long positives = examples.stream().filter(Example::positive).count();
        double probability = (positives + 1.0) / (examples.size() + 2.0);
        if (level >= MAX_DEPTH || examples.size() < 2 * minLeaf || positives == 0 || positives == examples.size()) {
            return new Node(id, probability, examples.size(), null, null, null);
        }
        Split split = bestSplit(examples, (int) positives, minLeaf);
        if (split == null) {
            return new Node(id, probability, examples.size(), null, null, null);
        }
        List<Example> low = new ArrayList<>();
        List<Example> high = new ArrayList<>();
        for (Example example : examples) {
            (example.features().value(split.feature()) < split.threshold() ? low : high).add(example);
        }
        return new Node(id, probability, examples.size(), split,
                train(low, minLeaf, level + 1, id + ".1"),
                train(high, minLeaf, level + 1, id + ".2"));
    }

    private static Split bestSplit(List<Example> examples, int positives, int minLeaf) {
        int total = examples.size();
        double parentEntropy = entropy(positives, total);
        Split best = null;
        double bestGain = MIN_GAIN;
        for (Factor feature : Factor.values()) {
            List<Example> sorted = new ArrayList<>(examples);
            sorted.sort(Comparator.comparingDouble(example -> example.features().value(feature)));
            int lowPositives = 0;
            for (int cut = 1; cut <= total - minLeaf; cut++) {
                Example prev = sorted.get(cut - 1);
                if (prev.positive()) {
                    lowPositives++;
                }
                if (cut < minLeaf) {
                    continue;
                }
                double leftValue = prev.features().value(feature);
                double rightValue = sorted.get(cut).features().value(feature);
                double threshold = (leftValue + rightValue) / 2;
                if (threshold <= leftValue || threshold > rightValue) {
                    continue;
                }
                int highSize = total - cut;
                double childrenEntropy = (cut * entropy(lowPositives, cut)
                        + highSize * entropy(positives - lowPositives, highSize)) / total;
                double gain = parentEntropy - childrenEntropy;
                if (gain > bestGain) {
                    best = new Split(feature, threshold, gain);
                    bestGain = gain;
                }
            }
        }
        return best;
    }

    private static double entropy(int positives, int total) {
        if (positives == 0 || positives == total) {
            return 0;
        }
        double fraction = (double) positives / total;
        return -(fraction * Math.log(fraction) + (1 - fraction) * Math.log(1 - fraction)) / Math.log(2);
    }

    private static double predict(Node node, Features features, List<String> path) {
        if (node.split() == null) {
            path.add("Hoja · " + percent(node.probability()) + " de probabilidad estimada de una calificación de 4 o más ("
                    + node.samples() + " ejemplos).");
            return node.probability();
        }
        Split split = node.split();
        double value = features.value(split.feature());
        boolean low = value < split.threshold();
        String observed = percent(value);
        String threshold = percent(split.threshold());
        if (observed.equals(threshold) && value != split.threshold()) {
            path.add(split.feature().label + " · " + observed + (low ? " (justo por debajo del umbral)"
                    : " (justo por encima del umbral)"));
        } else {
            path.add(split.feature().label + " · " + observed + (low ? " < " : " ≥ ") + threshold);
        }
        return predict(low ? node.left() : node.right(), features, path);
    }

    private static void traverse(Node node, List<String> preorder, List<String> inorder, List<String> postorder) {
        if (node == null) {
            return;
        }
        String label = node.id() + " · " + node.label();
        preorder.add(label);
        traverse(node.left(), preorder, inorder, postorder);
        inorder.add(label);
        traverse(node.right(), preorder, inorder, postorder);
        postorder.add(label);
    }

    private static int depth(Node node) {
        return node == null ? 0 : 1 + Math.max(depth(node.left()), depth(node.right()));
    }

    private static Map<String, Object> describe(Node node) {
        if (node == null) {
            return null;
        }
        Map<String, Object> description = new LinkedHashMap<>();
        description.put("id", node.id());
        description.put("label", node.label());
        description.put("probability", node.probability());
        description.put("samples", node.samples());
        description.put("left", describe(node.left()));
        description.put("right", describe(node.right()));
        if (node.split() != null) {
            description.put("feature", node.split().feature().label);
            description.put("threshold", node.split().threshold());
            description.put("gain", node.split().gain());
        }
        return description;
    }

    private static double ratingScore(double rating) {
        return clamp((rating - 1) / 4);
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }

    private static String percent(double fraction) {
        return Double.toString(Math.round(1000 * fraction) / 10.0).replace('.', ',') + " %";
    }

    record Result(Data.Movie movie, double score, double content, double collaborative, double tree,
                  List<String> reasons, List<String> path) { }

    private enum Factor {
        CONTENT("Afinidad por contenido"),
        COLLABORATIVE("Afinidad colaborativa"),
        POPULARITY("Popularidad global"),
        DURATION("Ajuste de duración"),
        SUPPORT("Apoyo de perfiles similares");

        private final String label;

        Factor(String label) {
            this.label = label;
        }
    }

    private record Viewer(Data.Profile profile, Map<String, Data.Event> watched, Map<String, Totals> genres,
                          double preferredMinutes, List<Neighbor> neighbors) { }

    private record Neighbor(String id, Map<String, Data.Event> events, double similarity) { }

    private record Features(double content, double collaborative, double popularity, double durationFit,
                            int neighborCount) {
        double value(Factor factor) {
            return switch (factor) {
                case CONTENT -> content;
                case COLLABORATIVE -> collaborative;
                case POPULARITY -> popularity;
                case DURATION -> durationFit;
                case SUPPORT -> Math.min(1, neighborCount / 4.0);
            };
        }
    }

    private record Example(Features features, boolean positive) { }

    private record Split(Factor feature, double threshold, double gain) { }

    private record Node(String id, double probability, int samples, Split split, Node left, Node right) {
        String label() {
            return split == null ? "Hoja · " + percent(probability)
                    : split.feature().label + " < " + percent(split.threshold());
        }
    }

    private static final class Totals {
        private double sum;
        private int count;

        void add(double value) {
            sum += value;
            count++;
        }

        double smoothed(double prior, int priorCount) {
            int total = count + priorCount;
            return total == 0 ? prior : (sum + prior * priorCount) / total;
        }
    }
}

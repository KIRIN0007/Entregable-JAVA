package streamflix;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

final class Evaluation {
    private static final int FOLDS = 5;
    private static final int TOP_K = 5;
    private static final double RELEVANT_RATING = 4.0;
    private static final long FOLD_SEED = 428L;
    private static final List<String> MODELS = List.of(
            "popular", "content", "collaborative", "tree", "hybrid");

    private Evaluation() {
    }

    static Map<String, Object> evaluate(Data data) {
        Map<String, Data.Movie> moviesById = new LinkedHashMap<>();
        for (Data.Movie movie : data.movies()) {
            moviesById.put(movie.id(), movie);
        }

        Map<String, List<Data.Event>> laterEventsByUser = new LinkedHashMap<>();
        for (Data.Profile profile : data.profiles()) {
            laterEventsByUser.put(profile.id(), new ArrayList<>());
        }

        List<Data.Event> history = new ArrayList<>();
        for (Data.Event event : data.events()) {
            if (event.early()) {
                history.add(event);
            } else if (laterEventsByUser.containsKey(event.userId())
                    && moviesById.containsKey(event.movieId())) {
                laterEventsByUser.get(event.userId()).add(event);
            }
        }

        List<List<Data.Event>> folds = buildFolds(laterEventsByUser);
        Map<String, Totals> totalsByModel = new LinkedHashMap<>();
        for (String model : MODELS) {
            totalsByModel.put(model, new Totals());
        }

        Set<String> evaluatedUsers = new HashSet<>();
        int candidateCount = 0;
        int queryCount = 0;
        for (int fold = 0; fold < FOLDS; fold++) {
            List<Data.Event> training = new ArrayList<>();
            for (int other = 0; other < FOLDS; other++) {
                if (other != fold) {
                    training.addAll(folds.get(other));
                }
            }
            Engine engine = new Engine(data, history, training);

            Map<String, Map<String, Data.Event>> labelsByUser = new LinkedHashMap<>();
            for (Data.Event event : folds.get(fold)) {
                labelsByUser.computeIfAbsent(event.userId(), id -> new LinkedHashMap<>())
                        .put(event.movieId(), event);
            }

            for (Data.Profile profile : data.profiles()) {
                Map<String, Data.Event> labels = labelsByUser.get(profile.id());
                if (labels == null) {
                    continue;
                }
                int relevantCount = countRelevant(labels);
                if (relevantCount == 0) {
                    continue;
                }

                List<Data.Movie> candidates = new ArrayList<>(labels.size());
                for (String movieId : labels.keySet()) {
                    candidates.add(moviesById.get(movieId));
                }
                evaluatedUsers.add(profile.id());
                candidateCount += candidates.size();
                queryCount++;
                for (String model : MODELS) {
                    long started = System.nanoTime();
                    var ranked = engine.rank(profile, candidates, model);
                    long elapsed = System.nanoTime() - started;
                    List<Data.Event> rankedEvents = new ArrayList<>();
                    for (int index = 0; index < Math.min(TOP_K, ranked.size()); index++) {
                        rankedEvents.add(labels.get(ranked.get(index).movie().id()));
                    }
                    totalsByModel.get(model).add(rankedEvents, relevantCount, elapsed);
                }
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (String model : MODELS) {
            rows.add(totalsByModel.get(model).asRow(model, queryCount));
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("folds", FOLDS);
        report.put("profiles", evaluatedUsers.size());
        report.put("events", candidateCount);
        report.put("queries", queryCount);
        report.put("k", TOP_K);
        report.put("method", "Validación cruzada de 5 folds con historial inicial fijo y reparto por usuario y relevancia.");
        report.put("rows", rows);
        report.put("notes", List.of(
                "Los eventos posteriores de cada fold se reservan para prueba. Los otros cuatro folds se usan para entrenar.",
                "Cada ranking usa solo las películas con calificación reservada para ese usuario en el fold. "
                        + "Se incluyen los pares de usuario y fold con al menos una calificación de 4 o más.",
                "Precisión, exhaustividad y NDCG se promedian por par de usuario y fold. "
                        + "La precisión divide el número de aciertos entre 5.",
                "La satisfacción simulada y los minutos vistos son medias por recomendación en el top 5, "
                        + "calculadas con los valores del conjunto de prueba.",
                "La latencia es el tiempo medio local para ordenar los candidatos. "
                        + "Puede variar entre ejecuciones."));
        return report;
    }

    private static List<List<Data.Event>> buildFolds(Map<String, List<Data.Event>> laterEventsByUser) {
        List<List<Data.Event>> folds = new ArrayList<>(FOLDS);
        for (int fold = 0; fold < FOLDS; fold++) {
            folds.add(new ArrayList<>());
        }

        Random random = new Random(FOLD_SEED);
        int nextFold = 0;
        for (List<Data.Event> events : laterEventsByUser.values()) {
            List<Data.Event> relevant = new ArrayList<>();
            List<Data.Event> other = new ArrayList<>();
            for (Data.Event event : events) {
                if (isRelevant(event)) {
                    relevant.add(event);
                } else {
                    other.add(event);
                }
            }
            nextFold = distribute(relevant, folds, nextFold, random);
            nextFold = distribute(other, folds, nextFold, random);
        }
        return folds;
    }

    private static int distribute(List<Data.Event> events, List<List<Data.Event>> folds,
            int nextFold, Random random) {
        Collections.shuffle(events, random);
        for (Data.Event event : events) {
            folds.get(nextFold).add(event);
            nextFold = (nextFold + 1) % FOLDS;
        }
        return nextFold;
    }

    private static int countRelevant(Map<String, Data.Event> labels) {
        int count = 0;
        for (Data.Event event : labels.values()) {
            if (isRelevant(event)) {
                count++;
            }
        }
        return count;
    }

    private static boolean isRelevant(Data.Event event) {
        return event.rating() >= RELEVANT_RATING;
    }

    private static double discount(int zeroBasedRank) {
        return Math.log(2) / Math.log(zeroBasedRank + 2);
    }

    private static final class Totals {
        private double precision;
        private double recall;
        private double ndcg;
        private double ratings;
        private long watchMinutes;
        private long latencyNanos;
        private int recommendations;

        void add(List<Data.Event> rankedEvents, int relevantCount, long elapsedNanos) {
            int hits = 0;
            double discountedGain = 0;
            for (int index = 0; index < rankedEvents.size(); index++) {
                Data.Event event = rankedEvents.get(index);
                if (isRelevant(event)) {
                    hits++;
                    discountedGain += discount(index);
                }
                ratings += event.rating();
                watchMinutes += event.watchedMinutes();
            }
            double idealGain = 0;
            for (int index = 0; index < Math.min(TOP_K, relevantCount); index++) {
                idealGain += discount(index);
            }
            precision += (double) hits / TOP_K;
            recall += (double) hits / relevantCount;
            ndcg += discountedGain / idealGain;
            recommendations += rankedEvents.size();
            latencyNanos += elapsedNanos;
        }

        Map<String, Object> asRow(String model, int queries) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("model", model);
            row.put("precision", average(precision, queries));
            row.put("recall", average(recall, queries));
            row.put("ndcg", average(ndcg, queries));
            row.put("satisfaction", average(ratings, recommendations));
            row.put("watchMinutes", average(watchMinutes, recommendations));
            row.put("latencyMs", average(latencyNanos / 1_000_000.0, queries));
            return row;
        }

        private double average(double sum, int count) {
            return count == 0 ? 0.0 : sum / count;
        }
    }
}

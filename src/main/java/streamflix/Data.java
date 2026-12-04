package streamflix;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

record Data(List<Movie> movies, List<Profile> profiles, List<Event> events) {
    private static final long SEED = 42816L;
    private static final int DEMO_PROFILES = 8;
    private static final String CATALOG_HEADER = "id;titulo;generos;anio;duracion;sinopsis;arte;fuente";

    record Movie(String id, String title, List<String> genres, int year, int minutes,
                 String description, String art, String sourceUrl) {}

    record Profile(String id, String name, String tagline, List<String> genres) {}

    record Event(String userId, String movieId, double rating, int watchedMinutes, boolean early) {}

    static Data load() throws IOException {
        List<Movie> movies = readCatalog();
        List<Profile> profiles = new ArrayList<>(List.of(
                new Profile("valeria", "Valeria", "Explora historias fuera de este mundo.", List.of("Ciencia ficción", "Aventura")),
                new Profile("mateo", "Mateo", "Sigue las pistas y disfruta la tensión.", List.of("Misterio", "Suspenso")),
                new Profile("camila", "Camila", "Prefiere historias sobre personas y vínculos.", List.of("Romance", "Drama")),
                new Profile("nicolas", "Nicolás", "Le gustan la animación y los mundos imaginarios.", List.of("Animación", "Fantasía")),
                new Profile("sofia", "Sofía", "Descubre historias reales y lugares nuevos.", List.of("Documental", "Aventura")),
                new Profile("alex", "Álex", "Busca humor, ritmo y personajes ingeniosos.", List.of("Comedia", "Animación")),
                new Profile("dani", "Dani", "Combina curiosidad científica y misterio.", List.of("Ciencia ficción", "Misterio")),
                new Profile("nuevo", "Perfil nuevo", "Empieza con el catálogo y califica lo que te guste.", List.of())
        ));
        List<List<String>> tastes = profiles.subList(0, DEMO_PROFILES - 1).stream()
                .map(Profile::genres).toList();
        for (int i = 0; i < 42; i++) {
            profiles.add(new Profile("sim-" + (i + 1), "Perfil simulado " + (i + 1),
                    "Participante sintético de la evaluación.", tastes.get(i % tastes.size())));
        }
        return new Data(List.copyOf(movies), List.copyOf(profiles), simulate(movies, profiles));
    }

    List<Profile> demoProfiles() {
        return profiles.subList(0, DEMO_PROFILES);
    }

    private static List<Movie> readCatalog() throws IOException {
        List<Movie> movies = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        try (InputStream input = Data.class.getResourceAsStream("/data/movies.csv")) {
            if (input == null) {
                throw new IOException("Falta /data/movies.csv en el producto.");
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                if (!CATALOG_HEADER.equals(reader.readLine())) {
                    throw new IOException("El encabezado de /data/movies.csv es inválido.");
                }
                int row = 1;
                for (String line; (line = reader.readLine()) != null; ) {
                    row++;
                    if (line.isBlank()) {
                        continue;
                    }
                    String[] fields = line.split(";", -1);
                    if (fields.length != 8 || !isMovieId(fields[0]) || !ids.add(fields[0])) {
                        throw new IOException("Registro de catálogo inválido en la fila " + row + ".");
                    }
                    try {
                        int year = Integer.parseInt(fields[3]);
                        int minutes = Integer.parseInt(fields[4]);
                        URI source = URI.create(fields[7]);
                        if (year <= 0 || minutes <= 0 || !"https".equalsIgnoreCase(source.getScheme())
                                || source.getHost() == null || source.getUserInfo() != null) {
                            throw new IllegalArgumentException("Se requiere un año y una duración positivos y una fuente HTTPS.");
                        }
                        movies.add(new Movie(fields[0], fields[1], List.of(fields[2].split("\\|")),
                                year, minutes, fields[5], fields[6], fields[7]));
                    } catch (IllegalArgumentException ex) {
                        throw new IOException("Metadatos inválidos en la fila " + row + " del catálogo.", ex);
                    }
                }
            }
        }
        if (movies.size() < 48) {
            throw new IOException("El catálogo de demostración requiere por lo menos 48 películas.");
        }
        return movies;
    }

    static boolean isMovieId(String value) {
        return value.matches("[a-z0-9-]+");
    }

    private static List<Event> simulate(List<Movie> movies, List<Profile> profiles) {
        Random random = new Random(SEED);
        List<Event> events = new ArrayList<>();
        Movie featured = movies.stream().filter(movie -> movie.id().equals("interestelar"))
                .findFirst().orElse(movies.get(0));
        for (Profile profile : profiles) {
            if (profile.genres().isEmpty()) {
                continue;
            }
            List<Movie> available = new ArrayList<>(movies);
            Collections.shuffle(available, random);
            if (profile.id().equals("valeria")) {
                available.remove(featured);
                available.add(20, featured);
            }
            double ratingBias = random.nextGaussian() * 0.19;
            boolean prefersShortMovies = random.nextBoolean();
            for (int i = 0; i < 48; i++) {
                Movie movie = available.get(i);
                boolean primary = movie.genres().contains(profile.genres().get(0));
                boolean secondary = movie.genres().contains(profile.genres().get(1));
                double taste = primary && secondary ? 1.95 : primary ? 1.42 : secondary ? 0.99 : 0;
                double titleEffect = (Math.floorMod(movie.id().hashCode(), 11) - 5) * 0.066;
                double lengthEffect = prefersShortMovies && movie.minutes() <= 100 ? 0.21 : 0;
                double rating = Math.round(2.45 + taste + titleEffect + ratingBias + lengthEffect
                        + random.nextGaussian() * 0.70);
                rating = Math.max(1, Math.min(5, rating));
                double completion = Math.max(0.05, Math.min(1,
                        0.15 + 0.155 * rating + random.nextGaussian() * 0.15));
                events.add(new Event(profile.id(), movie.id(), rating,
                        (int) Math.round(movie.minutes() * completion), i < 14));
            }
        }
        return List.copyOf(events);
    }
}

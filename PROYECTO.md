# StreamFlix · Propuesta de recomendación de películas

Trabajo final PIAD-428 · Artificial Intelligence with Machine Learning in Java

## Problema y solución

El caso plantea que StreamFlix ordena el catálogo por géneros populares y rankings generales. El prototipo en **Java 17** usa el historial de cada perfil, sus preferencias declaradas y las características de las películas para ordenar títulos aún por ver. Un servidor HTTP integrado en Java sirve la interfaz y la API. La interfaz permite explorar el catálogo, comparar modelos, inspeccionar la ruta del árbol y revisar la evaluación.

```mermaid
flowchart LR
    A["Catálogo de películas, perfiles e interacciones"] --> B["Carga y preparación en Java"]
    B --> C["Historial inicial"]
    B --> D["Interacciones posteriores etiquetadas"]
    C --> E["Popularidad, contenido y similitud"]
    D --> F["Entrenamiento del árbol según el fold"]
    E --> F
    E --> G["Ordenamiento de candidatas"]
    F --> G
    G --> H["Interfaz web, motivos y ruta de decisión"]
    D --> I["Etiquetas de prueba reservadas"]
    G --> J["Evaluación de los cinco modelos"]
    I --> J
    J --> K["Panel con métricas y comparación"]
```

## Datos y patrones

El catálogo contiene **60 películas reales** con identificador, título, géneros, año, duración, sinopsis y un enlace de referencia por título. Las fotografías temáticas cuentan con créditos en la interfaz. Hay **50 perfiles simulados**, ocho disponibles en la demostración y 42 adicionales para la evaluación. Cada interacción registra identificadores de perfil y película, calificación de 1 a 5, minutos vistos y pertenencia al historial inicial o al período posterior. La simulación es reproducible mediante una semilla y genera **2 352 interacciones** únicas por perfil y título. [Catálogo CSV](src/main/resources/data/movies.csv) · [Preparación de datos](src/main/java/streamflix/Data.java)

- En 756 interacciones con al menos un género declarado en común, la nota media fue **3,66/5**. En las otras 1 596 fue **2,41/5**.
- La correlación de Pearson entre calificación y fracción de la película vista fue **0,725** en las 2 352 interacciones. La simulación incorpora afinidad por género al generar calificaciones y las usa para generar el tiempo visto. Las asociaciones describen ese escenario ficticio.

## Modelos y recursividad

| Modelo | Cómo ordena las películas |
| --- | --- |
| Popularidad | Usa una media global suavizada de las calificaciones del historial inicial. Es la referencia experimental para el ranking general del caso. |
| Contenido | Combina los géneros declarados, el historial ponderado por calificación y finalización, y la duración de los títulos bien valorados. Funciona con géneros declarados desde el primer uso. |
| Colaborativo | Calcula similitud coseno con calificaciones centradas en 3 para títulos compartidos. Pondera las valoraciones de hasta 12 perfiles similares y usa popularidad si el apoyo es escaso. Requiere solapamiento entre historiales. |
| Árbol de decisión | Estima si la calificación alcanzará 4. Elige la variable y el umbral que más reducen la entropía entre afinidad por contenido, afinidad colaborativa, popularidad, duración y apoyo de vecinos. |
| Híbrido | Combina las señales anteriores. Usa contenido y popularidad cuando el perfil declaró gustos y aún carece de historia, y solo popularidad cuando también faltan preferencias. |

El árbol adapta a características numéricas el principio de ganancia de información visto en ID3. La construcción se llama recursivamente sobre los dos subconjuntos. Termina al alcanzar el límite de profundidad, al tener pocas muestras, al quedar una sola clase o al agotarse las divisiones con ganancia suficiente. La predicción recorre una rama por nodo hasta la hoja. La interfaz muestra preorden, inorden y postorden para seguir la visita de los nodos y ver la ruta de cada recomendación. El árbol de demostración tiene **47 nodos, 6 niveles y 1 666 ejemplos** de entrenamiento. [Motor de recomendaciones](src/main/java/streamflix/Engine.java)

## Validación y comparación

El evaluador conserva **686 eventos iniciales** como historial fijo. Divide **1 666 eventos posteriores** en cinco folds de forma reproducible, equilibrando por perfil y relevancia. Por fold, el árbol se entrena con los otros cuatro. Cada modelo ordena las mismas candidatas etiquetadas reservadas para cada usuario. La evaluación comprende **49 perfiles, 236 rankings y 1 610 candidatas reservadas** de los pares perfil-fold con al menos una película relevante. El perfil nuevo sirve para probar el arranque en frío en la interfaz.

Una calificación de 4 o más cuenta como relevante. La precisión@5 divide los aciertos entre cinco. El recall@5 los divide entre las películas relevantes reservadas y el NDCG@5 premia que aparezcan al inicio de la lista. La satisfacción simulada es la nota media y el tiempo es el promedio de minutos vistos por título recomendado en el top 5. Los valores siguientes proceden de ejecutar el evaluador Java con el catálogo del proyecto. La interfaz los presenta en **Laboratorio → Evaluación de modelos**. [Evaluador de cinco folds](src/main/java/streamflix/Evaluation.java)

| Modelo | Precisión@5 | Recall@5 | NDCG@5 | Satisfacción (1 a 5) | Minutos vistos | Latencia local por ranking (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Popularidad | 25,93 % | 77,12 % | 55,59 % | 2,86 | 69,78 | 0,155 |
| Contenido | **31,53 %** | **94,56 %** | **81,55 %** | 2,97 | 71,02 | 0,138 |
| Colaborativo | 27,80 % | 82,91 % | 58,78 % | 2,90 | 70,63 | 0,085 |
| Árbol de decisión | 30,08 % | 89,12 % | 76,91 % | 2,98 | 71,79 | 0,084 |
| Híbrido | 31,10 % | 92,23 % | 79,48 % | **3,00** | **71,95** | 0,086 |

El híbrido, seleccionado inicialmente en la interfaz, supera al ranking global en **5,17 puntos porcentuales de precisión**, **0,14 puntos de calificación** y **2,17 minutos por título recomendado** en esta simulación. Contenido obtuvo la mayor precisión, recall y NDCG. La simulación favorece las señales de género por su diseño. La latencia incluye puntuación, generación de explicaciones y ordenamiento. Proviene de una corrida local y varía con el equipo y la JVM. Para medir el efecto con audiencia real se plantea un piloto A/B con asignación por perfil, catálogo común e instrumentación de impresiones, reproducción, minutos y encuesta.

### Formato de encuesta para el piloto

Tras mostrar cinco recomendaciones, registrar un código seudónimo de participante, el grupo asignado y la fecha. Usar una escala de 1 (muy en desacuerdo) a 5 (muy de acuerdo) para estas afirmaciones.

1. Las películas sugeridas coincidieron con mis gustos.
2. Las sugerencias me ayudaron a encontrar algo que quisiera ver.
3. Entre las sugerencias encontré opciones suficientemente variadas.

Agregar una pregunta de elección «¿Reprodujiste alguna sugerencia?» y un comentario opcional. Reportar número de respuestas, nota media por ítem, porcentaje de respuestas 4 o 5 y minutos por sesión junto con la tasa de reproducción. Registrar por separado la encuesta y el tiempo observado mediante eventos.

## Despliegue y costos del piloto

Para un piloto de hasta **100 participantes**, se estima una instancia Java de 2 vCPU y 4 GB de RAM tras un proxy con HTTPS. Una base de datos relacional guardaría catálogo, perfiles y eventos y un almacenamiento cifrado de 20 GB alojaría respaldos e informes. Se incluirían monitoreo de latencia y errores, acceso por roles y conservación acotada de eventos. El prototipo usa un catálogo real e interacciones sintéticas. Para la operación se propone revisar las normas técnicas del entorno, aplicar la guía de seguridad y salud del laboratorio y dimensionar recursos según carga para evitar consumo ocioso.

| Concepto | Supuesto | Costo estimado |
| --- | --- | ---: |
| Adaptación del producto | 32 h × S/ 75 | S/ 2 400 por única vez |
| Validación y piloto | 12 h × S/ 60 | S/ 720 por única vez |
| Integración y despliegue | 8 h × S/ 75 | S/ 600 por única vez |
| Servidor Java y base de datos | S/ 90 + S/ 105 al mes | S/ 195 al mes |
| Respaldos y monitoreo | S/ 20 + S/ 25 al mes | S/ 45 al mes |
| Mantenimiento | 4 h × S/ 75 al mes | S/ 300 al mes |
| **Total** | **Implementación y operación** | **S/ 3 720 iniciales + S/ 540 al mes** |

Las tarifas son supuestos presupuestarios en PEN para dimensionar el piloto. El alcance económico cubre la recomendación y da por disponible el servicio de streaming. El presupuesto del primer año sería **S/ 10 200** con doce meses al costo estimado.

## Material del curso aplicado

- **Anime Lab, semana 14.** El catálogo, los casos base y los tres recorridos recursivos en Java pasan al explorador del árbol de recomendaciones. Las ramas de StreamFlix se aprenden con calificaciones sintéticas.
- **Anime Lab, semana 15.** La lectura de CSV, el catálogo navegable, la API y la comparación de modelos sirven de referencia. StreamFlix calcula las afinidades en Java y evalúa el ranking top 5 mediante validación cruzada.
- **Semana 16.** La lectura, exploración y limpieza del lunes orientan la preparación de datos. El taller HO-01 aporta nodos y ramas, HO-02 aporta entropía y ganancia, y HO-03 muestra entrenamiento y predicción supervisados. Los ejercicios ID3 del miércoles orientan la implementación recursiva y la explicación del árbol.

## Casos de referencia

- **Netflix.** Gomez-Uribe y Hunt describen una arquitectura con varios algoritmos de personalización y un proceso que combina experimentación fuera de línea con pruebas A/B de retención y participación. Para StreamFlix, el antecedente justifica complementar la validación técnica con un piloto en audiencia. [The Netflix Recommender System](https://doi.org/10.1145/2843948)
- **YouTube.** Covington, Adams y Sargin documentan una implementación a gran escala con generación de candidatos y ordenamiento como etapas distintas. El prototipo aplica ese patrón al construir la lista de candidatas elegibles y ordenar sus afinidades. [Deep Neural Networks for YouTube Recommendations](https://research.google/pubs/deep-neural-networks-for-youtube-recommendations/)

Fuente académica de requisitos. **PIAD-428 · Trabajo final**, páginas 2 a 4. Las cinco preguntas guía quedan cubiertas en Datos, Modelos y Validación.

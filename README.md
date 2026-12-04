# StreamFlix

StreamFlix demuestra cómo un recomendador de películas aprende a partir del historial. Incluye un catálogo de 60 películas ficticias, ocho perfiles de demostración y cinco modelos comparables. Las recomendaciones, el árbol y la evaluación se calculan en Java.

## Abrir la aplicación

En Windows, abre **Abrir StreamFlix.cmd**. Necesitas Java 17 o una versión superior. La ventana de consola mantiene encendido el servidor y abre el navegador en [127.0.0.1:8787](http://127.0.0.1:8787/).

También puedes iniciar el producto desde una terminal. El ZIP de entrega incluye el JAR en la carpeta `build`. Si descargaste solo el código fuente de GitHub, ejecuta primero la sección **Compilar desde el código**.

```powershell
java -jar build/StreamFlix.jar --open
```

Usa `--port 8788` si el puerto habitual está ocupado. `--data carpeta` permite elegir dónde se guardan las calificaciones de la demo. Por defecto se guardan en `streamflix-runtime/ratings.csv`. Los cambios son específicos de cada perfil.

## Recorrido de demostración

1. En **Para ti**, cambia de Valeria a Mateo y compara las primeras sugerencias. Abre una película para ver las señales que aportaron a su afinidad.
2. En **Catálogo**, busca «Orbita» sin tilde o filtra por género. Califica una película para guardarla en el historial y actualizar la selección.
3. Elige **Perfil nuevo** para observar el arranque por popularidad. Añade una calificación y vuelve a la selección para ver cómo aparece la primera señal personalizada.
4. En **Laboratorio**, compara los cinco modelos y usa los recorridos de preorden, inorden y postorden para explorar el árbol recursivo.

## Compilar desde el código

Ejecuta el comando desde la raíz del proyecto con un JDK 17 o superior. La compilación usa herramientas del JDK y no requiere instalar dependencias.

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\Compilar.ps1
```

`src/main/java/streamflix` contiene el servidor, los datos y los modelos. `src/main/resources/data/movies.csv` contiene el catálogo. `src/main/resources/web` contiene la interfaz y sus recursos visuales. Las imágenes se generaron para esta demostración.

La [propuesta del trabajo final en PDF](Propuesta%20StreamFlix.pdf) contiene el esquema de arquitectura, la metodología, los resultados, el formato de satisfacción y los costos estimados. También está disponible como [documento editable en Markdown](PROYECTO.md). El ZIP adjunta capturas de escritorio, del laboratorio y de la vista móvil.

## Demo pública

El `Dockerfile` compila el código Java, empaqueta el catálogo y la interfaz, y arranca el servidor en el puerto que indica `PORT`. Render usa un servicio web con runtime Docker. La ruta `/api/health` comprueba que la aplicación esté lista.

Las calificaciones de la demo pública se guardan durante la sesión de cada navegador y se reinician al vencer la sesión o cuando se reinicia la instancia. La versión local conserva sus calificaciones en el CSV.

## Imágenes de la demostración

La [portada](src/main/resources/web/assets/hero.webp) y las [carátulas por género](src/main/resources/web/assets/posters) se crearon con la herramienta de generación de imágenes incorporada. Las indicaciones fueron una escena de ciencia ficción original con una astronauta en un salar nocturno ante una luna eclipsada, en formato panorámico y con espacio oscuro para el texto, y una cuadrícula cinematográfica de 12 escenas de géneros distintos sin títulos ni marcas.

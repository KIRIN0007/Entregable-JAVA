FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /src

COPY src/main/java/ ./java/
RUN mkdir classes \
    && find java -type f -name '*.java' | LC_ALL=C sort > sources.txt \
    && javac --release 17 --add-modules jdk.httpserver -encoding UTF-8 -d classes @sources.txt

COPY src/main/resources/ ./resources/
RUN jar --create --file streamflix.jar --main-class streamflix.App -C classes . -C resources .

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app

COPY --from=build /src/streamflix.jar ./streamflix.jar
RUN install -d -m 0750 -o 10001 -g 10001 /app/streamflix-runtime
USER 10001:10001

ENV PORT=10000
EXPOSE 10000
CMD ["java", "-Xms24m", "-Xmx192m", "-XX:MaxMetaspaceSize=128m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=2", "--add-modules", "jdk.httpserver", "-jar", "/app/streamflix.jar", "--host", "0.0.0.0", "--public-demo"]

# Load generator image: build once, run on any machine close to the system under test (e.g. an EC2 in the same region).
#   docker build -t perf-scala .
#   docker run --rm -v "$PWD/results:/app/results" perf-scala CheckoutSimulation -DbaseUrl=https://staging.example.com -Dtps=60
FROM eclipse-temurin:17-jdk

WORKDIR /app

# Dependencies first so they are cached between builds
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -q -B dependency:go-offline test-compile || true

COPY src src
COPY run.sh .
RUN ./mvnw -q -B test-compile

ENTRYPOINT ["./run.sh"]
CMD ["CheckoutSimulation"]

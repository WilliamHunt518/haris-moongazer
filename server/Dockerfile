# HARIS Moongazer container. Based on the original Docker setup by Yash Brid (SooratiLab/haris PR #19).
#   docker compose up --build        (from server/), then open http://localhost:44101
# The Google Maps key is passed at run time via HARIS_MAPS_KEY; never bake it into the image.
#
# The same image runs the online demo: start it with the gateway command instead (see fly.toml and
# docs/hosting.md), which gives each visitor a private simulator in hosted mode.
FROM gradle:8.14.3-jdk21 AS build
WORKDIR /src
COPY --chown=gradle:gradle build.gradle settings.gradle ./
COPY --chown=gradle:gradle src ./src
RUN gradle --no-daemon -q installDist

# PRISM 4.8.1 for the live estimates in the PFM scenarios (Linux x86-64 build from the PRISM GitHub release)
FROM eclipse-temurin:21-jre AS prism
ARG PRISM_VERSION=4.8.1
ADD https://github.com/prismmodelchecker/prism/releases/download/v${PRISM_VERSION}/prism-${PRISM_VERSION}-linux64-x86.tar.gz /tmp/prism.tar.gz
RUN mkdir -p /opt/prism && tar -xzf /tmp/prism.tar.gz -C /opt/prism --strip-components=1 \
 && cd /opt/prism && ./install.sh >/dev/null

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/build/install/haris-moongazer /opt/haris
COPY --from=prism /opt/prism /opt/prism
COPY web ./web
COPY logging.properties loggingForStudy.properties ./
RUN mkdir -p log
EXPOSE 44101
# The start script reads JAVA_OPTS (not PRISM_HOME); this points the PFM estimates at the bundled PRISM.
ENV JAVA_OPTS="-Dprism.home=/opt/prism"
CMD ["/opt/haris/bin/haris-moongazer"]

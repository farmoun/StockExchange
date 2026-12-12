#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if [[ $# -eq 0 ]]; then
  tasks=(verifyMinecraftCompatibility)
else
  tasks=("$@")
fi

java_major=0
if command -v java >/dev/null 2>&1; then
  java_version="$(java -version 2>&1 | awk -F '"' '/version/ { print $2; exit }')"
  if [[ "$java_version" == 1.* ]]; then
    java_major="${java_version#1.}"
    java_major="${java_major%%.*}"
  elif [[ "$java_version" =~ ^([0-9]+) ]]; then
    java_major="${BASH_REMATCH[1]}"
  fi
fi

if (( java_major >= 17 )); then
  exec bash "${repo_root}/gradlew" --no-daemon "${tasks[@]}"
fi

if ! command -v docker >/dev/null 2>&1; then
  echo "JDK 17+ was not found and Docker is unavailable. Install JDK 17 or Docker." >&2
  exit 1
fi

if ! docker image inspect eclipse-temurin:17-jdk >/dev/null 2>&1; then
  echo "Pulling eclipse-temurin:17-jdk..."
  docker pull eclipse-temurin:17-jdk
fi

wrapper_properties="${repo_root}/gradle/wrapper/gradle-wrapper.properties"
gradle_version="$(sed -n 's/.*gradle-\([0-9.]*\)-bin\.zip.*/\1/p' "$wrapper_properties" | head -n 1)"
gradle_distribution_home=""
if [[ -n "$gradle_version" ]]; then
  gradle_distribution_home="$(find "$HOME/.gradle/wrapper/dists/gradle-${gradle_version}-bin" \
    -type f -path "*/gradle-${gradle_version}/bin/gradle" -print -quit 2>/dev/null || true)"
  if [[ -n "$gradle_distribution_home" ]]; then
    gradle_distribution_home="$(dirname "$(dirname "$gradle_distribution_home")")"
  fi
fi

gradle_command=(bash -c '
  tr -d "\r" < gradlew > /tmp/gradlew
  chmod +x /tmp/gradlew
  ln -sfn "$PWD/gradle" /tmp/gradle
  exec /tmp/gradlew "$@"
' bash)
docker_mounts=()
if [[ -n "$gradle_distribution_home" ]]; then
  docker_mounts+=(--volume "${gradle_distribution_home}:/opt/gradle:ro")
  gradle_command=(/opt/gradle/bin/gradle)
fi

docker run --rm \
  --volume "${repo_root}:/workspace" \
  --volume "stockexchange-gradle-cache:/root/.gradle" \
  "${docker_mounts[@]}" \
  --workdir /workspace \
  eclipse-temurin:17-jdk \
  "${gradle_command[@]}" \
  --no-daemon \
  --continue \
  --project-cache-dir /tmp/stockexchange-project-cache \
  "${tasks[@]}"

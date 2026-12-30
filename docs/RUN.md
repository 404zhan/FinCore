# Run locally

## Docker Compose

Use Docker with Compose v2. The default stack runs the API and PostgreSQL. The dashboard is bundled with the Java application. Generate local credentials once, from the repository root. Keep the ignored .env file alongside the Compose file.

```bash
(umask 077; set -C; printf 'PGPASSWORD=%s\nFINCORE_SECRET=%s\n' \
  "$(openssl rand -hex 24)" "$(openssl rand -hex 40)" > .env)
docker compose up --build -d
docker compose logs -f app
```

Open [the dashboard](http://localhost:8080). Select **Explore a demo account** to create fictional data or register with a fictional email and a password unique to this sandbox. The demo login is lost on reload.

Check `curl -fsS http://localhost:8080/actuator/health`. Stop with `docker compose down`. The named database volume persists. Changing the password in .env will not change an initialized database password.

To enable the optional broker and cache, run the following with the same .env file. Give the Kafka broker time to start. The default single-node container uses automatic topic creation.

```bash
STREAM_EVENTS=true CACHE_RECEIPTS=true docker compose --profile events up --build -d
docker compose --profile events logs -f broker app
# When finished
docker compose --profile events down
```

## Java and PostgreSQL

Requires JDK 21, a running PostgreSQL server with a database-creation role and PostgreSQL client utilities. The supplied Maven wrapper retrieves Maven on first use. In a Bash shell, configure PGUSER, PGHOST, PGPORT and PGPASSWORD for a local development instance. The following uses new databases. Choose unique names if these already exist.

```bash
export PGUSER=fincore PGHOST=127.0.0.1 PGPORT=5432
read -rs -p 'Local PostgreSQL password: ' PGPASSWORD
export PGPASSWORD
export FINCORE_SECRET=$(openssl rand -hex 40)
createdb fincore_test
createdb fincore
PGDATABASE=fincore_test ./mvnw clean verify
PGDATABASE=fincore java -Xmx512m -jar target/fincore-1.0.0.jar
```

The migration runs at startup. To use your existing local PostgreSQL role, replace PGUSER above. The application and tests need DDL permissions in their own databases. The application binds to loopback by default. Change SERVER_PORT if 8080 is busy. JaCoCo reports appear under `target/site/jacoco/index.html`.

## Reproduce the load test

Use an idle machine, Python 3.10+, Bash, psql and the Java build above. In the same configured shell, with the other Java process stopped, create a **fresh** database. The harness creates 24 fictional users. It overwrites the local reports in bench/. Use a separate checkout to preserve the recorded numbers.

```bash
export PGDATABASE=fincore_bench PORT=18089 SERVER_PORT=18089
createdb "$PGDATABASE"
java -Xmx512m -jar target/fincore-1.0.0.jar &
server_pid=$!
until curl -fsS "http://127.0.0.1:$PORT/actuator/health"; do
  kill -0 "$server_pid" || exit 1
  sleep 1
done
bench/run.sh
kill "$server_pid"
```

Run the same procedure at the baseline revision in a different checkout and new database to compare workers. Keep Redis and Kafka disabled. `PORT` is read by the harness. `SERVER_PORT` is read by Spring. The CSV captures SQL execution time only. Your results will depend on hardware, load, disk and runtime versions.

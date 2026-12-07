# Backend

Ring/Jetty backend for Runthis.

```
lein test
lein run
```

The server listens on port 3000 by default. You can pass another port:

```
lein run 3001
```

During development the backend serves the frontend from `../frontend/public`.

## Tasks

Tasks are Clojure namespaces that register a task map with
`runthis.run/register-task!`:

```clojure
(ns my-task
  (:require
   [runthis.run :as run]))

(defn execute [parameters]
  (println "building" (:git-version-to-build parameters))
  (run/run-command! ["make"]))

(run/register-task! :my-task
                    {:task-function execute
                     :parameters [{:key :git-version-to-build
                                   :default "master"}]})
```

The task function receives a map of parameter values. A task must be a map
with a `:task-function`, and every parameter must be a map with a keyword
`:key`. The task page pre-fills each parameter with its `:default`. Each
parameter may also have a `:label` and a `:description`. `run-command!` runs
the command in the run workspace and streams stdout and stderr into the run
output.

See `test/runthis/test_app.clj` for a complete example.

## Run directories

Each run creates:

```
runs/<task id>/<run number>/
runs/<task id>/<run number>/workspace/
runs/<task id>/<run number>/output.txt
runs/<task id>/<run number>/metadata.edn
```

`workspace/` is where the task runs its commands. `output.txt` contains stdout
and stderr. `metadata.edn` contains the final run state after the task finishes.

The run number is the next available number for that task. Runs from all
previous server starts remain under `runs/` and are listed by the UI.

## API

```
POST /api/runs
POST /api/start-run          {:id :runthis :parameters {:branch "master"}}
POST /api/run-output         {:id :runthis :number 1 :offset 0}
```

`/api/run-output` returns the next chunk of output and the current status.
`/api/start-run` returns 503 while the server is shutting down.

## Shutdown

On SIGINT or SIGTERM the server enters a grace period. It stops accepting new
runs, keeps serving the UI and API so the shutdown state is visible, waits for
all running tasks to finish, and then stops.

## Building a single jar

From the repository root:

```
./build.sh
```

This builds the frontend, copies it into `backend/resources/public`, and runs
`lein uberjar`. The resulting standalone jar contains both the backend and the
frontend:

```
java -jar target/uberjar/runthis-0.1.0-SNAPSHOT-standalone.jar
```

# Runthis

Minimal Clojure/ClojureScript CI server.

The backend is a Ring application running on Jetty. It serves the static
frontend files and exposes Transit JSON API methods. The frontend is a
shadow-cljs, Reagent and cljs-ajax single-page application.

## Running the backend

```
cd backend
lein test
lein run
```

The backend listens on http://localhost:3000 and serves
`../frontend/public`. Start it from the `backend` directory so it can find the
frontend files.

## Running the frontend

```
cd frontend
npm install
npx shadow-cljs watch app
```

Open http://localhost:3000 while the backend is running.

## Tasks

Tasks register themselves in `runthis.run/tasks-atom` with a task map:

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
output. `println` calls in the task function are written to the run output as
well.

The task page shows a text field for every declared parameter. The values
used for a run are stored in the run metadata and shown in the run list.

## Run dashboard

The front page lists every registered task by id. Clicking a task opens its
deep URL:

```
/task/<task id>
```

The task page shows a `home/<task id>` breadcrumb, text fields for the task
parameters, a **Run** button, all runs for that task, and the selected run's
log. Pressing **Run** uses the current parameter values and creates:

```
runs/<task id>/<run number>/
runs/<task id>/<run number>/workspace/
runs/<task id>/<run number>/output.txt
runs/<task id>/<run number>/metadata.edn
```

`workspace/` is where the task runs its commands. `output.txt` contains stdout
and stderr. `metadata.edn` contains the final run state after the task finishes.

The run number is the next available number for that task. The UI polls the
backend while a run is in progress and appends stdout to the log view. Every
run on disk is listed, including runs from previous server starts.

## API

```
POST /api/runs
POST /api/start-run          {:id :runthis :parameters {:branch "master"}}
POST /api/cancel-run         {:id :runthis :number 1}
POST /api/run-output         {:id :runthis :number 1 :offset 0}
```

`/api/run-output` returns the next chunk of output and the current status.
`/api/cancel-run` stops a running run and marks it `:cancelled`.
`/api/start-run` returns 503 while the server is shutting down.

## Shutdown

On SIGINT or SIGTERM the server enters a grace period. It stops accepting new
runs, keeps serving the UI and API so the shutdown state is visible, waits for
all running tasks to finish, and then stops.

## Building a single jar

```
./build.sh
```

The script builds an optimized frontend bundle, copies `frontend/public` into
`backend/resources/public`, and runs `lein uberjar`. The frontend files are
then packaged inside the standalone jar and served from the classpath.

Run the jar from any directory:

```
java -jar backend/target/uberjar/runthis-0.1.0-SNAPSHOT-standalone.jar
```

To build the jar manually:

```
cd frontend
npx shadow-cljs release app
mkdir -p ../backend/resources/public
cp -R public/. ../backend/resources/public/
cd ../backend
lein uberjar
```

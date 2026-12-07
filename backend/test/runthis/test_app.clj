(ns runthis.test-app
  (:require
    [runthis.core :as runthis]
    [runthis.run :as run]))


(defn build []
  (run/run-command! ["bash" "-c" "echo ready > status"])

  (println "ready."))

(defn start-server []

  (run/register-tasks! {:build build})
  (runthis/start-server {:port 8889}))

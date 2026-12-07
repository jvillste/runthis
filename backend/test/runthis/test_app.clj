(ns runthis.test-app
  (:require
   [runthis.core :as runthis]
   [runthis.run :as run]))


(defn build [parameters]
  (run/run-command! ["bash" "-c" "echo ready > status"])

  (println (:git-version-to-build parameters) "ready."))

(defn start-server []
  (run/register-tasks! {:build {:task-function build
                                :parameters [{:key :git-version-to-build
                                              :default "master"}]}})
  (runthis/start-server {:port 8889}))

(ns runthis.test-app
  (:require
   [runthis.core :as runthis]
   [runthis.run :as run])
  (:gen-class))

(defn build [parameters]
  (run/run-command! ["git" "clone" "https://github.com/jvillste/runthis.git" (:git-version-to-build parameters)])
  (println (:git-version-to-build parameters) "ready."))

(def default-port 8889)

(defn start-server [& [port]]
  (run/register-tasks! {:build {:task-function build
                                :parameters [{:key :git-version-to-build
                                              :default "master"}]}})
  (runthis/start-server {:port (or port default-port)}))

(defn -main [& [port]]
  (start-server (if port
                  (Integer/parseInt port)
                  default-port)))

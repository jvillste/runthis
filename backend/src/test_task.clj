(ns test-task
  (:require
   [runthis.run :as run]))

(defn execute [workspace-directory]
  ;; (run/run-command! workspace-directory
  ;;                   "git"
  ;;                   "clone"
  ;;                   "https://github.com/jvillste/runthis.git"
  ;;                   ".")

  ;; (run/run-command! workspace-directory
  ;;                   "./build.sh")

  (dotimes [line-number 50]
    (spit "count" (str line-number) {:append true})
    (println "wrote" line-number)
    (Thread/sleep 1000))

  (println "ready."))

(run/register-task! :runthis execute)

(run/register-task! :runthis-2 execute)

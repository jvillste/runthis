(ns dev
  (:require [clojure.tools.namespace.repl :as repl]
            [runthis.core :as runthis]))

(defonce server-atom (atom nil))

(defn stop-server []
  (when @server-atom
    (doto @server-atom
      .stop
      .join)

    (reset! server-atom nil)))

(defn stop []
  (stop-server))

(defn start []
  (reset! server-atom
          (runthis/start-server)))

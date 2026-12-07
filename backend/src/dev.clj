(ns dev
  (:require [runthis.test-app :as test-app]))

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
          (test-app/start-server)))

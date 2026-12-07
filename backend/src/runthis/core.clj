(ns runthis.core
  (:require
   [clojure.java.io :as io]
   [clojure.string :as string]
   [clojure.test :refer [deftest is]]
   [cognitect.transit :as transit]
   [ring.adapter.jetty :as jetty]
   [ring.middleware.file :as file]
   [ring.middleware.resource :as resource]
   [ring.util.response :as response]
   [runthis.run :as run])
  (:import
   (java.io ByteArrayOutputStream)))

(def frontend-public-path "../frontend/public")

(defonce server-atom (atom nil))
(defonce shutdown-hook-atom (atom nil))

(defn get-hello [name]
  (str "hello " name "!"))

(deftest test-get-hello
  (is (= "hello world!"
         (get-hello "world"))))

(defn to-transit-string [value]
  (let [output-stream (ByteArrayOutputStream. 4096)
        writer (transit/writer output-stream :json)]
    (transit/write writer value)
    (.toString output-stream)))

(defn transit-response [body]
  {:status 200
   :headers {"Content-Type" "application/transit+json"}
   :body (to-transit-string body)})

(defn read-transit-body [request]
  (when-some [body (:body request)]
    (with-open [input-stream body]
      (transit/read (transit/reader input-stream :json)))))

(defn wrap-api-method [handler uri api-handler]
  (fn [request]
    (if (= uri (:uri request))
      (api-handler request)
      (handler request))))

(defn not-found-handler [_request]
  {:status 404
   :headers {"Content-Type" "text/plain"}
   :body "Not found"})

(defn hello-handler [request]
  (let [name (:name (read-transit-body request))]
    (if (string? name)
      (transit-response (get-hello name))
      (assoc (transit-response "name is required")
             :status 400))))

(defn run-list-handler [_request]
  (transit-response (run/list-runs)))

(defn start-run-handler [request]
  (let [{:keys [id parameters]} (read-transit-body request)
        task-id (run/normalize-task-id id)]
    (cond
      (run/shutting-down?)
      (assoc (transit-response {:error "server is shutting down"})
             :status 503)

      (and task-id (run/task-exists? task-id))
      (try
        (transit-response (run/start-run! task-id parameters))
        (catch clojure.lang.ExceptionInfo exception-info
          (assoc (transit-response {:error (.getMessage exception-info)})
                 :status 503)))

      :else
      (assoc (transit-response {:error "unknown task"})
             :status 400))))

(defn cancel-run-handler [request]
  (let [{:keys [id number]} (read-transit-body request)
        task-id (run/normalize-task-id id)
        number (if (string? number)
                 (parse-long number)
                 number)]
    (if (and task-id (number? number))
      (try
        (transit-response (run/cancel-run! task-id number))
        (catch clojure.lang.ExceptionInfo exception-info
          (assoc (transit-response {:error (.getMessage exception-info)})
                 :status 409)))
      (assoc (transit-response {:error "task id and run number are required"})
             :status 400))))

(defn run-output-handler [request]
  (let [{:keys [id number offset]} (read-transit-body request)
        task-id (run/normalize-task-id id)
        number (if (string? number)
                 (parse-long number)
                 number)]
    (if (and task-id (number? number))
      (transit-response (run/output-for-run task-id number offset))
      (assoc (transit-response {:error "task id and run number are required"})
             :status 400))))

(defn running-from-jar? []
  (when-some [source-resource (io/resource "runthis/core.clj")]
    (string/includes? (str source-resource) "jar:")))

(defn index-response []
  (or (response/resource-response "public/index.html")
      (when (and (not (running-from-jar?))
                 (.exists (io/file frontend-public-path "index.html")))
        (response/file-response "index.html" {:root frontend-public-path}))))

(defn wrap-serve-index-html [handler]
  (fn [request]
    (if (or (= "/" (:uri request))
            (string/starts-with? (:uri request) "/task/"))
      (or (index-response)
          (handler request))
      (handler request))))

(defn wrap-frontend-directory [handler]
  (if (and (not (running-from-jar?))
           (.exists (io/file frontend-public-path)))
    (file/wrap-file handler frontend-public-path)
    handler))

(def handler (-> not-found-handler
                 (resource/wrap-resource "public")
                 (wrap-serve-index-html)
                 (wrap-frontend-directory)
                 (wrap-api-method "/api/get-hello" hello-handler)
                 (wrap-api-method "/api/runs" run-list-handler)
                 (wrap-api-method "/api/start-run" start-run-handler)
                 (wrap-api-method "/api/cancel-run" cancel-run-handler)
                 (wrap-api-method "/api/run-output" run-output-handler)))

(defn shutdown! []
  (run/begin-shutdown!)
  (run/wait-for-running-runs)
  (when-some [server @server-atom]
    (.stop ^org.eclipse.jetty.server.Server server)
    (reset! server-atom nil)))

(defn install-shutdown-hook! []
  (when-not @shutdown-hook-atom
    (let [shutdown-hook (Thread. ^Runnable (fn []
                                             (shutdown!))
                                 "runthis-shutdown")]
      (.addShutdownHook (Runtime/getRuntime) shutdown-hook)
      (reset! shutdown-hook-atom shutdown-hook))))

(defn start-server [& [{:keys [port] :or {port 9999}}]]
  (let [server (jetty/run-jetty handler
                                {:port port
                                 :join? false})]
    (reset! server-atom server)
    (install-shutdown-hook!)
    server))

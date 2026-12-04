(ns runthis.core
  (:gen-class)
  (:require
   [clojure.java.io :as io]
   [clojure.string :as string]
   [clojure.test :refer [deftest is]]
   [cognitect.transit :as transit]
   [ring.adapter.jetty :as jetty]
   [ring.middleware.file :as file]
   [ring.middleware.resource :as resource]
   [ring.util.response :as response]
   [runthis.run :as run]
   [test-task])
  (:import
   (java.io ByteArrayOutputStream)))

(def frontend-public-path "../frontend/public")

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
  (let [task-id (run/normalize-task-id (:id (read-transit-body request)))]
    (if (and task-id (run/task-exists? task-id))
      (transit-response (run/start-run! task-id))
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

(defonce server-atom (atom nil))

(defn stop-server []
  (when @server-atom
    (doto @server-atom
      .stop
      .join)

    (reset! server-atom nil)))

(def default-port 9999)

(defn start-server [& [{:keys [port] :or {port default-port}}]]
  (reset! server-atom
          (jetty/run-jetty handler
                           {:port port
                            :join? false})))

(defn -main [& [port]]
  (start-server {:port (if port
                         (Integer/parseInt port)
                         default-port)}))

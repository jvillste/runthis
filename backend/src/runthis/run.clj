(ns runthis.run
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.java.process :as process]
   [clojure.stacktrace :as stacktrace]
   [clojure.test :refer [deftest is]])
  (:import
   (java.io OutputStream PrintWriter)
   (java.nio.charset StandardCharsets)
   (java.time Instant)))

(def runs-directory "runs")

(defonce tasks-atom (atom {}))
(defonce runs-atom (atom {}))
(defonce run-cancellations-atom (atom {}))
(defonce run-futures-atom (atom {}))
(defonce run-cancelled-atom (atom #{}))
(defonce run-lock (Object.))
(defonce shutting-down-atom (atom false))
(defonce shutdown-lock (Object.))

(defn shutting-down? []
  @shutting-down-atom)

(defn begin-shutdown! []
  (locking shutdown-lock
    (reset! shutting-down-atom true)))

(defn running-run-ids [runs]
  (->> runs
       (keep (fn [[run-id run]]
               (when (= :running (:status run))
                 run-id)))
       vec))

(deftest test-running-run-ids
  (is (= [[:runthis 1]]
         (running-run-ids {[:runthis 1] {:status :running}
                           [:runthis 2] {:status :succeeded}}))))

(deftest test-begin-shutdown
  (with-redefs [shutting-down-atom (atom false)]
    (is (false? (shutting-down?)))
    (begin-shutdown!)
    (is (true? (shutting-down?)))))

(defn wait-for-running-runs []
  (loop []
    (when (seq (running-run-ids @runs-atom))
      (Thread/sleep 100)
      (recur))))

(def ^:dynamic *run-output* nil)
(def ^:dynamic *register-cancellation* nil)

(defn register-task! [task-id task]
  (swap! tasks-atom assoc task-id task))

(defn register-tasks! [tasks]
  (reset! tasks-atom tasks))

(defn task-parameters [task-id]
  (:parameters (get @tasks-atom task-id)))

(defn task-exists? [task-id]
  (contains? @tasks-atom task-id))

(defn normalize-task-id [task-id]
  (cond
    (keyword? task-id) task-id
    (string? task-id) (keyword task-id)
    :else nil))

(defn task-id-string [task-id]
  (name task-id))

(defn run-directory [task-id number]
  (io/file runs-directory (task-id-string task-id) (str number)))

(defn workspace-directory [task-id number]
  (io/file (run-directory task-id number) "workspace"))

(defn output-file [task-id number]
  (io/file (run-directory task-id number) "output.txt"))

(defn metadata-file [task-id number]
  (io/file (run-directory task-id number) "metadata.edn"))

(defn next-run-number [run-numbers]
  (if (empty? run-numbers)
    1
    (inc (apply max run-numbers))))

(deftest test-next-run-number
  (is (= 1
         (next-run-number #{})))
  (is (= 3
         (next-run-number #{1 2})))
  (is (= 4
         (next-run-number #{1 3}))))

(deftest test-run-directory
  (is (= (io/file "runs" "runthis" "2")
         (run-directory :runthis 2))))

(deftest test-workspace-directory
  (is (= (io/file "runs" "runthis" "2" "workspace")
         (workspace-directory :runthis 2))))

(deftest test-output-file
  (is (= (io/file "runs" "runthis" "2" "output.txt")
         (output-file :runthis 2))))

(deftest test-metadata-file
  (is (= (io/file "runs" "runthis" "2" "metadata.edn")
         (metadata-file :runthis 2))))

(defn directory-files [directory]
  (when (.exists directory)
    (.listFiles directory)))

(defn existing-run-numbers [task-id]
  (->> (directory-files (io/file runs-directory (task-id-string task-id)))
       (keep (fn [file]
               (when (.isDirectory file)
                 (parse-long (.getName file)))))
       set))

(defn next-run-number-for-task [task-id]
  (next-run-number (existing-run-numbers task-id)))

(defn create-run-directory! [task-id number]
  (let [directory (run-directory task-id number)]
    (.mkdirs directory)
    directory))

(defn create-workspace-directory! [run-directory]
  (let [directory (io/file run-directory "workspace")]
    (.mkdirs directory)
    directory))

(defn task-id-strings []
  (->> (directory-files (io/file runs-directory))
       (filter (fn [file]
                 (.isDirectory file)))
       (map (fn [file]
              (.getName file)))
       sort))

(defn read-metadata [file]
  (when (.exists file)
    (try
      (edn/read-string (slurp file))
      (catch Throwable _throwable
        nil))))

(defn write-metadata! [file run]
  (spit file (pr-str (dissoc run :output))))

(defn run-summary [task-id number]
  (let [run (get @runs-atom [task-id number])
        metadata (when-not run
                   (read-metadata (metadata-file task-id number)))]
    {:id task-id
     :number number
     :status (or (:status run) (:status metadata) :finished)
     :run-directory (str (run-directory task-id number))
     :workspace-directory (str (workspace-directory task-id number))
     :output-file (str (output-file task-id number))
     :metadata-file (str (metadata-file task-id number))
     :parameters (or (:parameters run) (:parameters metadata))
     :started-at (or (:started-at run) (:started-at metadata))
     :finished-at (or (:finished-at run) (:finished-at metadata))}))

(defn run-identifiers []
  (let [stored-runs (for [id-string (task-id-strings)
                          :let [task-id (keyword id-string)]
                          number (existing-run-numbers task-id)]
                      [task-id number])]
    (->> (concat stored-runs
                 (keys @runs-atom))
         distinct
         (sort-by (fn [[task-id number]]
                    [(task-id-string task-id) number]))
         vec)))

(defn task-summary [task-id]
  {:id task-id
   :parameters (task-parameters task-id)})

(defn list-runs []
  {:task-ids (->> (keys @tasks-atom)
                  (sort-by task-id-string)
                  vec)
   :tasks (->> (keys @tasks-atom)
               (sort-by task-id-string)
               (mapv task-summary))
   :shutting-down? (shutting-down?)
   :runs (mapv (fn [[task-id number]]
                 (run-summary task-id number))
               (run-identifiers))})

(defn write-output! [text]
  (when *run-output*
    (*run-output* text)))

(defn task-output-stream [write!]
  (proxy [OutputStream] []
    (write
      ([value]
       (if (bytes? value)
         (write! (String. ^bytes value StandardCharsets/UTF_8))
         (write! (String. (byte-array [(byte value)]) StandardCharsets/UTF_8))))
      ([bytes offset length]
       (write! (String. ^bytes bytes (int offset) (int length) StandardCharsets/UTF_8))))))

(deftest test-task-output-stream
  (let [output (atom "")
        stream (task-output-stream (fn [text]
                                     (swap! output str text)))]
    (.write stream (.getBytes "hello" StandardCharsets/UTF_8))
    (is (= "hello"
           @output))))

(defn task-output-writer [write!]
  (PrintWriter. (task-output-stream write!) true))

(deftest test-task-output-writer
  (let [output (atom "")
        writer (task-output-writer (fn [text]
                                     (swap! output str text)))]
    (.println writer "hello")
    (is (= "hello\n"
           @output))))

(def ^:dynamic *current-task-workspace-directory*)

(defn run-command! [command]
  (let [process-handle (apply process/start {:dir *current-task-workspace-directory*
                                             :out :pipe
                                             :err :stdout}
                              command)]
    (when *register-cancellation*
      (*register-cancellation* (fn []
                                 (.destroyForcibly ^java.lang.Process process-handle))))
    (with-open [reader (io/reader (process/stdout process-handle))]
      (doseq [line (line-seq reader)]
        (write-output! (str line "\n"))))
    (let [exit-value @(process/exit-ref process-handle)]
      (when-not (zero? exit-value)
        (throw (ex-info (str "command failed with exit value " exit-value)
                        {:command command
                         :exit-value exit-value}))))))

(defn finished-status [cancelled? throwable]
  (cond
    cancelled? :cancelled
    throwable :failed
    :else :succeeded))

(deftest test-finished-status
  (is (= :succeeded
         (finished-status false nil)))
  (is (= :failed
         (finished-status false (ex-info "boom" {}))))
  (is (= :cancelled
         (finished-status true (ex-info "boom" {})))))

(defn record-run-finish! [run-id metadata-file cancelled? throwable]
  (swap! runs-atom assoc-in [run-id :status] (finished-status cancelled? throwable))
  (when cancelled?
    (swap! runs-atom update run-id dissoc :error))
  (when throwable
    (swap! runs-atom assoc-in [run-id :error] (.getMessage throwable)))
  (swap! runs-atom assoc-in [run-id :finished-at] (str (Instant/now)))
  (write-metadata! metadata-file (get @runs-atom run-id)))

(defn register-run-cancellation! [run-id cancel!]
  (swap! run-cancellations-atom update run-id (fnil conj []) cancel!))

(defn record-cancellation-request! [run-id metadata-file]
  (swap! runs-atom assoc-in [run-id :status] :cancelled)
  (swap! runs-atom assoc-in [run-id :finished-at] (str (Instant/now)))
  (write-metadata! metadata-file (get @runs-atom run-id)))

(defn run-task! [task-id parameters]
  (locking shutdown-lock
    (when (shutting-down?)
      (throw (ex-info "server is shutting down" {:id task-id})))
    (let [task (get @tasks-atom task-id)
          task-function (:task-function task)]
      (when-not task-function
        (throw (ex-info "unknown task" {:id task-id})))
      (let [[number run-directory workspace-directory output-file metadata-file]
            (locking run-lock
              (let [number (next-run-number-for-task task-id)
                    run-directory (create-run-directory! task-id number)
                    workspace-directory (create-workspace-directory! run-directory)
                    output-file (output-file task-id number)
                    metadata-file (metadata-file task-id number)]
                [number run-directory workspace-directory output-file metadata-file]))
            run-id [task-id number]
            run {:id task-id
                 :number number
                 :status :running
                 :run-directory (str run-directory)
                 :workspace-directory (str workspace-directory)
                 :output-file (str output-file)
                 :metadata-file (str metadata-file)
                 :parameters parameters
                 :started-at (str (Instant/now))
                 :output ""}]
        (swap! runs-atom assoc run-id run)
        (let [run-future
              (future
                (with-open [writer (io/writer output-file)]
                  (let [write! (fn [text]
                                 (when (= :running (:status (get @runs-atom run-id)))
                                   (.write writer text)
                                   (.flush writer)
                                   (swap! runs-atom update-in [run-id :output] (fnil str "") text)))
                        task-writer (task-output-writer write!)]
                    (let [failure (atom nil)]
                      (try
                        (binding [*run-output* write!
                                  *out* task-writer
                                  *register-cancellation* (fn [cancel!]
                                                            (register-run-cancellation! run-id cancel!))
                                  *current-task-workspace-directory* workspace-directory]
                          (task-function parameters))
                        (catch Throwable throwable
                          (when-not (contains? @run-cancelled-atom run-id)
                            (reset! failure throwable)
                            (write! (with-out-str
                                      (stacktrace/print-stack-trace throwable)))))
                        (finally
                          (.flush task-writer)
                          (record-run-finish! run-id metadata-file
                                              (contains? @run-cancelled-atom run-id)
                                              @failure)
                          (swap! run-cancellations-atom dissoc run-id)
                          (swap! run-cancelled-atom disj run-id)
                          (swap! run-futures-atom dissoc run-id)))))))]
          (swap! run-futures-atom assoc run-id run-future)
          (when (future-done? run-future)
            (swap! run-futures-atom dissoc run-id)))
        (run-summary task-id number)))))

(deftest test-run-task-rejected-while-shutting-down
  (with-redefs [shutting-down-atom (atom true)]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo
                          #"shutting down"
                          (run-task! :any-task {})))))

(defn running-run? [task-id number]
  (= :running (:status (run-summary task-id number))))

(defn cancel-run! [task-id number]
  (let [run-id [task-id number]]
    (when-not (running-run? task-id number)
      (throw (ex-info "run is not running" {:id task-id :number number})))
    (swap! run-cancelled-atom conj run-id)
    (record-cancellation-request! run-id (metadata-file task-id number))
    (doseq [cancel! (get @run-cancellations-atom run-id)]
      (try
        (cancel!)
        (catch Throwable _throwable
          nil)))
    (when-some [run-future (get @run-futures-atom run-id)]
      (future-cancel run-future))
    (run-summary task-id number)))

(deftest test-cancel-run-for-finished-run
  (is (thrown? clojure.lang.ExceptionInfo
               (cancel-run! :missing-task 999))))

(deftest test-failing-run-is-marked-failed
  (let [directory (str (java.nio.file.Files/createTempDirectory
                        "runthis-failing"
                        (make-array java.nio.file.attribute.FileAttribute 0)))]
    (with-redefs [runs-directory directory]
      (register-task! :failing-task
                      {:task-function (fn [_parameters]
                                        (throw (ex-info "boom" {})))})
      (run-task! :failing-task {})
      (loop [attempt 0]
        (when (and (< attempt 100)
                   (= :running (:status (run-summary :failing-task 1))))
          (Thread/sleep 20)
          (recur (inc attempt))))
      (is (= :failed
             (:status (run-summary :failing-task 1))))
      (is (re-find #"boom"
                   (slurp (output-file :failing-task 1)))))))

(defn start-run! [task-id parameters]
  (when-not (task-exists? task-id)
    (throw (ex-info "unknown task" {:id task-id})))
  (run-task! task-id parameters))

(deftest test-run-task-passes-parameters
  (let [directory (str (java.nio.file.Files/createTempDirectory
                        "runthis-parameters"
                        (make-array java.nio.file.attribute.FileAttribute 0)))]
    (with-redefs [runs-directory directory]
      (register-tasks! {:parameterized-task
                        {:task-function (fn [parameters]
                                          (println (:branch parameters)))
                         :parameters [{:key :branch
                                       :default "master"}]}})
      (run-task! :parameterized-task {:branch "feature"})
      (loop [attempt 0]
        (when (and (< attempt 100)
                   (= :running (:status (run-summary :parameterized-task 1))))
          (Thread/sleep 20)
          (recur (inc attempt))))
      (is (= {:branch "feature"}
             (:parameters (run-summary :parameterized-task 1))))
      (is (re-find #"feature"
                   (slurp (output-file :parameterized-task 1)))))))

(defn normalize-offset [offset]
  (cond
    (number? offset) (max 0 offset)
    (string? offset) (max 0 (or (parse-long offset) 0))
    :else 0))

(deftest test-normalize-offset
  (is (= 0
         (normalize-offset nil)))
  (is (= 0
         (normalize-offset -1)))
  (is (= 5
         (normalize-offset "5"))))

(defn output-for-run [task-id number offset]
  (let [run-id [task-id number]
        run (get @runs-atom run-id)
        active-output (:output run)
        run-output-file (output-file task-id number)
        output (if (some? active-output)
                 active-output
                 (if (.exists run-output-file)
                   (slurp run-output-file)
                   ""))
        offset (normalize-offset offset)
        next-offset (count output)
        metadata (when-not run
                   (read-metadata (metadata-file task-id number)))]
    {:id task-id
     :number number
     :output (subs output (min offset next-offset))
     :next-offset next-offset
     :status (or (:status run) (:status metadata) :finished)}))

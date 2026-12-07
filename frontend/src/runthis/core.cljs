(ns runthis.core
  (:require
   [ajax.core :as ajax]
   [clojure.string :as string]
   [reagent.core :as reagent]
   [reagent.dom :as dom]
   [reitit.frontend :as frontend]
   [reitit.frontend.easy :as easy]))

(defonce state-atom
  (reagent/atom {:task-ids []
                 :tasks []
                 :runs []
                 :selected-run nil
                 :parameter-values {}
                 :output ""
                 :output-offset 0
                 :shutting-down? false
                 :error nil}))

(defonce match-atom (reagent/atom nil))
(defonce poll-timer-atom (atom nil))
(defonce clock-atom (reagent/atom (js/Date.now)))
(defonce clock-timer-atom (atom nil))

(defn call-api [uri handler & [{:keys [body error-handler]}]]
  (ajax/POST uri
    {:format :transit
     :handler handler
     :error-handler (or error-handler
                        (fn [_error]
                          (swap! state-atom assoc
                                 :error "request failed")))
     :params body}))

(defn same-run? [first-run second-run]
  (and (some? first-run)
       (= (:id first-run) (:id second-run))
       (= (:number first-run) (:number second-run))))

(defn stop-polling []
  (when-some [timer @poll-timer-atom]
    (js/clearInterval timer)
    (reset! poll-timer-atom nil)))

(defn fetch-runs []
  (call-api "/api/runs"
            (fn [{:keys [task-ids tasks runs shutting-down?]}]
              (swap! state-atom assoc
                     :task-ids task-ids
                     :tasks tasks
                     :runs runs
                     :shutting-down? shutting-down?))
            {:error-handler (fn [_error]
                              (swap! state-atom assoc
                                     :error "could not load runs"))}))

(defn any-running-run? []
  (or (some (fn [run]
              (= :running (:status run)))
            (:runs @state-atom))
      (= :running (:status (:selected-run @state-atom)))))

(defn start-clock []
  (when-not @clock-timer-atom
    (reset! clock-timer-atom
            (js/setInterval (fn []
                              (when (any-running-run?)
                                (reset! clock-atom (js/Date.now))
                                (fetch-runs)))
                            1000))))

(defn fetch-output [run]
  (call-api "/api/run-output"
            (fn [{:keys [output next-offset status]}]
              (when (same-run? run (:selected-run @state-atom))
                (swap! state-atom
                       (fn [state]
                         (-> state
                             (update :output str output)
                             (assoc :output-offset next-offset)
                             (assoc-in [:selected-run :status] status))))
                (when (not= :running status)
                  (stop-polling)
                  (fetch-runs))))
            {:body {:id (:id run)
                    :number (:number run)
                    :offset (:output-offset @state-atom)}
             :error-handler (fn [_error]
                              (stop-polling)
                              (swap! state-atom assoc
                                     :error "could not load run output"))}))

(defn start-polling [run]
  (stop-polling)
  (reset! poll-timer-atom
          (js/setInterval (fn []
                            (fetch-output run))
                          500)))

(defn select-run [run]
  (stop-polling)
  (swap! state-atom assoc
         :selected-run run
         :output ""
         :output-offset 0
         :error nil)
  (when (= :running (:status run))
    (start-polling run))
  (fetch-output run))

(defn start-run [task-id parameters]
  (stop-polling)
  (swap! state-atom assoc :error nil)
  (call-api "/api/start-run"
            (fn [run]
              (swap! state-atom assoc
                     :selected-run run
                     :output ""
                     :output-offset 0)
              (fetch-runs)
              (start-polling run)
              (fetch-output run))
            {:body {:id task-id
                    :parameters parameters}
             :error-handler (fn [_error]
                              (swap! state-atom assoc
                                     :error "could not start run")
                              (fetch-runs))}))

(defn cancel-run [run]
  (swap! state-atom assoc :error nil)
  (call-api "/api/cancel-run"
            (fn [_run]
              (fetch-runs))
            {:body {:id (:id run)
                    :number (:number run)}
             :error-handler (fn [_error]
                              (swap! state-atom assoc
                                     :error "could not cancel run"))}))

(defn task-id-from-match [match]
  (when-some [task-id-string (get-in match [:parameters :path :task-id])]
    (keyword task-id-string)))

(defn task-parameters [tasks task-id]
  (or (:parameters (some (fn [task]
                           (when (= task-id (:id task))
                             task))
                         tasks))
      []))

(defn parameter-value [task-id parameter]
  (let [key (:key parameter)
        values (get-in @state-atom [:parameter-values task-id])]
    (if (contains? values key)
      (get values key)
      (or (:default parameter) ""))))

(defn set-parameter-value [task-id key value]
  (swap! state-atom assoc-in [:parameter-values task-id key] value))

(defn task-parameter-values [task-id parameters]
  (into {}
        (map (fn [parameter]
               [(:key parameter) (parameter-value task-id parameter)])
             parameters)))

(defn format-parameters [parameters]
  (when (seq parameters)
    (->> parameters
         (sort-by (comp name key))
         (map (fn [[key value]]
                (str (name key) "=" value)))
         (string/join ", "))))

(defn parameter-input [task-id parameter value]
  [:label {:style {:display "flex"
                   :flex-direction "column"
                   :gap "4px"
                   :font-size "14px"}}
   [:span (or (:label parameter)
              (name (:key parameter)))]
   [:input {:type "text"
            :value value
            :placeholder (or (:default parameter) "")
            :onChange (fn [event]
                        (set-parameter-value task-id
                                             (:key parameter)
                                             (-> event .-target .-value)))
            :style {:padding "6px"
                    :border "1px solid lightgray"
                    :border-radius "6px"}}]])

(defn initialize-home-page [_match]
  (stop-polling))

(defn initialize-task-page [match]
  (stop-polling)
  (let [task-id (task-id-from-match match)
        selected-run (:selected-run @state-atom)]
    (if (= task-id (:id selected-run))
      (when (= :running (:status selected-run))
        (start-polling selected-run))
      (swap! state-atom assoc
             :selected-run nil
             :output ""
             :output-offset 0))))

(defn button [label on-click & [{:keys [disabled?]}]]
  [:div {:style {:background (if disabled? "#e0e0e0" "lightgray")
                 :color (if disabled? "gray" "inherit")
                 :padding "10px"
                 :cursor (if disabled? "default" "pointer")
                 :border-radius "10px"
                 :width "fit-content"}
         :onClick (when-not disabled? on-click)}
   label])

(defn toggle-run-button [task-id task-runs parameters shutting-down?]
  (if-some [running-run (last (filter (fn [run]
                                        (= :running (:status run)))
                                      task-runs))]
    [button "Cancel"
     (fn []
       (cancel-run running-run))]
    [button "Run"
     (fn []
       (start-run task-id parameters))
     {:disabled? shutting-down?}]))

(defn status-label [status]
  (case status
    :running "running"
    :succeeded "succeeded"
    :failed "failed"
    :cancelled "cancelled"
    "finished"))

(defn run-duration-milliseconds [run]
  (when-some [started-at-string (:started-at run)]
    (let [started-at (js/Date.parse started-at-string)
          finished-at (if-some [finished-at-string (:finished-at run)]
                        (js/Date.parse finished-at-string)
                        @clock-atom)]
      (when (and (not (js/isNaN started-at))
                 (not (js/isNaN finished-at)))
        (- finished-at started-at)))))

(defn format-duration [milliseconds]
  (when (some? milliseconds)
    (if (< milliseconds 1000)
      "<1s"
      (let [total-seconds (quot milliseconds 1000)
            hours (quot total-seconds 3600)
            minutes (quot (mod total-seconds 3600) 60)
            seconds (mod total-seconds 60)]
        (cond
          (pos? hours) (str hours "h " minutes "m " seconds "s")
          (pos? minutes) (str minutes "m " seconds "s")
          :else (str seconds "s"))))))

(defn pad-number [number]
  (if (< number 10)
    (str "0" number)
    (str number)))

(defn format-start-time [run]
  (when-some [started-at-string (:started-at run)]
    (let [started-at (js/Date. started-at-string)]
      (when-not (js/isNaN (.getTime started-at))
        (str (.getFullYear started-at)
             "-" (pad-number (inc (.getMonth started-at)))
             "-" (pad-number (.getDate started-at))
             " " (pad-number (.getHours started-at))
             ":" (pad-number (.getMinutes started-at))
             ":" (pad-number (.getSeconds started-at)))))))

(defn latest-run-for-task [runs task-id]
  (->> runs
       (filter (fn [run]
                 (= task-id (:id run))))
       (sort-by :number)
       last))

(defn task-link [task-id latest-run]
  [:a {:href (easy/href ::task {:task-id (name task-id)})
       :style {:display "block"
               :padding "12px"
               :border "1px solid lightgray"
               :border-radius "8px"
               :color "inherit"
               :text-decoration "none"}}
   [:div {:style {:display "flex"
                  :justify-content "space-between"
                  :gap "10px"}}
    [:div {:style {:display "flex"
                   :gap "10px"}}
     [:strong (name task-id)]
     (when latest-run
       [:div (or (format-start-time latest-run) "—")])]
    [:div {:style {:color "gray"}}
     (if latest-run
       (str (or (format-duration (run-duration-milliseconds latest-run))
                "—")
            " · "
            (status-label (:status latest-run)))
       "no runs")]]])

(defn run-row [run selected-run]
  [:div {:style (merge {:display "flex"
                        :justify-content "space-between"
                        :gap "10px"
                        :padding "8px"
                        :border "1px solid lightgray"
                        :border-radius "8px"
                        :cursor "pointer"}
                       (when (same-run? run selected-run)
                         {:background "lightblue"}))
         :onClick (fn []
                    (select-run run))}
   [:div {:style {:display "flex"
                  :flex-direction "column"
                  :gap "4px"
                  :flex "1"}}
    [:div {:style {:display "flex"
                   :gap "10px"}}
     [:div (str "#" (:number run))]
     [:div (or (format-start-time run) "—")]]
    (when-some [parameters-text (format-parameters (:parameters run))]
      [:div {:style {:color "gray"
                     :font-size "12px"}}
       parameters-text])]
   [:div {:style {:color "gray"
                  :text-align "right"}}
    (str (or (format-duration (run-duration-milliseconds run))
             "—")
         " · "
         (status-label (:status run)))]])

(defn output-view [output]
  [:pre {:style {:background "#111"
                 :color "#eee"
                 :padding "10px"
                 :min-height "300px"
                 :max-height "600px"
                 :overflow "auto"
                 :white-space "pre-wrap"
                 :font-size "12px"}}
   output])

(defn home-page [_match]
  (let [{:keys [task-ids runs]} @state-atom]
    [:div {:style {:display "flex"
                   :flex-direction "column"
                   :gap "10px"
                   :width "100%"
                   :max-width "700px"}}
     [:h1 "Tasks"]
     (if (empty? task-ids)
       [:div "No tasks registered."]
       (for [task-id task-ids]
         ^{:key (name task-id)}
         [task-link task-id (latest-run-for-task runs task-id)]))]))

(defn task-page [match]
  (let [task-id (task-id-from-match match)
        {:keys [task-ids tasks runs selected-run output shutting-down?]} @state-atom
        task-exists? (some (fn [id]
                             (= task-id id))
                           task-ids)
        task-runs (->> runs
                       (filter (fn [run]
                                 (= task-id (:id run))))
                       (sort-by :number >))
        parameters (task-parameters tasks task-id)
        parameter-values (task-parameter-values task-id parameters)
        selected-run (when (and (some? selected-run)
                                (= task-id (:id selected-run)))
                       selected-run)
        output (if selected-run
                 output
                 "")]
    [:div {:style {:display "flex"
                   :flex-direction "column"
                   :gap "20px"
                   :width "100%"
                   :max-width "1100px"}}
     [:div {:style {:font-size "18px"}}
      [:a {:href (easy/href ::home)
           :style {:color "inherit"}}
       "home"]
      "/"
      (name task-id)]

     (if task-exists?
       [:div {:style {:display "flex"
                      :flex-direction "column"
                      :gap "20px"}}
        [:div {:style {:display "flex"
                       :justify-content "space-between"
                       :align-items "center"}}
         [:h1 (name task-id)]
         [toggle-run-button task-id task-runs parameter-values shutting-down?]]

        (when (seq parameters)
          [:div {:style {:display "flex"
                         :flex-direction "column"
                         :gap "10px"
                         :padding "12px"
                         :border "1px solid lightgray"
                         :border-radius "8px"}}
           [:h2 {:style {:margin "0"
                         :font-size "16px"}}
            "Parameters"]
           (for [parameter parameters]
             ^{:key (name (:key parameter))}
             [parameter-input task-id parameter
              (get parameter-values (:key parameter))])])

        [:div {:style {:display "flex"
                       :gap "30px"
                       :align-items "flex-start"}}
         [:div {:style {:flex "1"
                        :display "flex"
                        :flex-direction "column"
                        :gap "10px"}}
          [:h2 "Runs"]
          (if (empty? task-runs)
            [:div "No runs yet."]
            (for [run task-runs]
              ^{:key (str (name (:id run)) "-" (:number run))}
              [run-row run selected-run]))]

         [:div {:style {:flex "2"
                        :display "flex"
                        :flex-direction "column"
                        :gap "10px"}}
          [:h2 "Run log"]
          [output-view output]]]]

       [:div "Task not found."])]))

(def routes
  [["/" {:name ::home
         :view home-page
         :initialize initialize-home-page}]
   ["/task/:task-id" {:name ::task
                      :view task-page
                      :initialize initialize-task-page}]])

(defn root-view []
  (let [{:keys [error shutting-down?]} @state-atom
        match @match-atom]
    [:div {:style {:display "flex"
                   :flex-direction "column"
                   :align-items "center"
                   :gap "20px"
                   :margin "30px"
                   :font-family "arial"}}
     (when shutting-down?
       [:div {:style {:background "#fff3cd"
                      :color "#664d03"
                      :border "1px solid #ffe69c"
                      :border-radius "8px"
                      :padding "12px"
                      :width "100%"
                      :max-width "1100px"
                      :box-sizing "border-box"
                      :text-align "center"}}
        "Server is shutting down. Waiting for running tasks to finish. New runs are not accepted."])
     (when error
       [:div {:style {:color "red"}}
        error])
     (when match
       (let [view (:view (:data match))]
         [view match]))]))

;; this is configured as :after-load in shadow-cljs.edn
;; to refresh the page after each change
(defn mount-root []
  (dom/render [root-view]
              (.getElementById js/document "app")))

(defn ^:export init! []
  (easy/start! (frontend/router routes {:conflicts nil})
               (fn [match]
                 (reset! match-atom match)
                 (when-some [initialize (-> match :data :initialize)]
                   (initialize match)))
               {:use-fragment false})
  (mount-root)
  (fetch-runs)
  (start-clock))

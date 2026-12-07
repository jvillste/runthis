(defproject runthis "0.1.0-SNAPSHOT"
  :description "Runthis CI server backend"
  :dependencies [[org.clojure/clojure "1.12.0"]
                 [ring/ring-core "1.15.5"]
                 [ring/ring-jetty-adapter "1.15.5"]
                 [com.cognitect/transit-clj "1.1.363"]
                 [org.clojure/tools.namespace "1.5.1"]]
  :main ^:skip-aot runthis.test-app
  :target-path "target/%s"
  :resource-paths ["resources"]
  :test-paths ["test" "src"]
  :source-paths ["test" "src"]
  :profiles {:uberjar {:aot :all
                       :jvm-opts ["-Dclojure.compiler.direct-linking=true"]}})

(ns conformance.portability-test
  "The portability scan reports debt (host requires, raw catch-alls, let-go
   core extras) and never fails a run on it. These tests pin the scan itself
   over strings."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [harness.portability :as p]))

(deftest scan-finds-host-require-behind-a-header
  (let [result (p/scan [{:path "attractor/a.lg"
                         :text ";; header\n;; (ns decoy [io :as io])\n(ns attractor.a (:require [os :as os]\n [json :as json] [clojure.string :as str]))\n(defn f [])"}])]
    (is (= '{attractor.a {:host-requires #{os json} :raw-catches 0 :core-extras #{}}} result))))

(deftest scan-counts-raw-catch-alls
  (let [text "(ns attractor.b)\n(defn f [] (try (g) (catch Object e e)))\n(deftest t (is (thrown? Object (g))) (is (thrown? Object (h))))\n;; (catch Object in a comment)\n(def s \"(catch Object in a string)\")"]
    (is (= 3 (get-in (p/scan [{:path "attractor/b.lg" :text text}]) ['attractor.b :raw-catches])))))

(deftest scan-lists-core-extras
  (let [text "(ns attractor.c)\n(defn f [] (sleep 10) (core/now) (base64-encode x))\n(def g (str \"(sleep 5)\"))"]
    (is (= '#{sleep now base64-encode}
           (get-in (p/scan [{:path "attractor/c.lg" :text text}]) ['attractor.c :core-extras])))))

(deftest scan-omits-clean-files
  (is (= {} (p/scan [{:path "attractor/d.lg"
                      :text "(ns attractor.d (:require [clojure.string :as str]))\n(defn f [x] (str/trim x))"}]))))

(deftest report-selection-excludes-the-runtime-layer
  (is (p/reportable-path? "attractor/agent.lg"))
  (is (p/reportable-path? "attractor/freehand/cli.lg"))
  (is (not (p/reportable-path? "attractor/rt/fs.cljc")))
  (is (not (p/reportable-path? "attractor/rt/impl/lg/fs.lg")))
  (is (not (p/reportable-path? "attractor/notes.md"))))

(deftest report-text-groups-by-namespace-then-kind-with-totals
  (let [debt (p/scan [{:path "attractor/a.lg" :text "(ns attractor.a (:require [os :as os]))\n(try 1 (catch Object e 2))\n(sleep 1)"}
                      {:path "attractor/b.lg" :text "(ns attractor.b (:require [io :as io] [os :as os]))"}])
        out (p/report-text debt)
        lines (str/split-lines out)]
    (is (= ["attractor.a" "attractor.b"] (filter #(re-matches #"attractor\.\w" %) lines)))
    (is (some #(str/includes? % "host requires: os") lines))
    (is (some #(str/includes? % "host requires: io os") lines))
    (is (some #(str/includes? % "raw catch-alls: 1") lines))
    (is (some #(str/includes? % "core extras: sleep") lines))
    (is (str/includes? out "2 namespaces with debt"))))

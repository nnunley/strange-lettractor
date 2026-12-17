(ns harness.discovery
  "Maps test file paths to test namespace names. Plain Clojure: the same
   discovery runs on every dialect the suite is ported to."
  (:require [clojure.string :as str]))

(def ^:private roots ["attractor/" "conformance/"])
(def ^:private extensions [".lg" ".cljc"])

(defn test-namespace
  "Namespace name for a path relative to test/, or nil unless the path is a
   `_test.lg` or `_test.cljc` file under attractor/ or conformance/."
  [relative-path]
  (let [ext (first (filter #(str/ends-with? relative-path (str "_test" %)) extensions))]
    (when (and ext (some #(str/starts-with? relative-path %) roots))
      (-> (subs relative-path 0 (- (count relative-path) (count ext)))
          (str/replace "/" ".")
          (str/replace "_" "-")))))

(defn test-namespaces
  "Sorted vector of the test namespace names among the relative paths."
  [relative-paths]
  (vec (sort (keep test-namespace relative-paths))))

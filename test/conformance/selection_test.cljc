(ns conformance.selection-test
  "Every front picks either the portable implementation or this dialect's own."
  (:require [clojure.test :refer [deftest is]]
            [conformance.layout-lint-test :as lint]
            [attractor.rt.dialect :as dialect]))

(deftest each-front-selected-portable-or-this-dialect
  (doseq [front lint/fronts]
    (require front)
    (is (contains? #{:portable dialect/current} @(ns-resolve front 'implementation))
        (str front))))

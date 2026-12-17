(ns conformance.math-test
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.math :as math]))

(deftest pow-raises-to-a-power
  (is (= 1024.0 (double (math/pow 2 10))))
  (is (= 0.5 (double (math/pow 2.0 -1.0)))))

(deftest floor-rounds-toward-negative-infinity
  (is (= 2.0 (double (math/floor 2.5))))
  (is (= -3.0 (double (math/floor -2.5))))
  (is (= 4.0 (double (math/floor 4.0)))))

(deftest random-is-a-double-in-the-unit-interval
  (let [xs (repeatedly 200 math/random)]
    (is (every? #(and (<= 0.0 %) (< % 1.0)) xs))
    (is (> (count (set xs)) 1))))

(ns conformance.error-test
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.error :as err]))

(deftest all-catches-ex-info-with-data
  (is (= {:a 1} (err/try* (throw (ex-info "x" {:a 1})) (catch :all e (ex-data e))))))

(deftest try-keeps-finally-and-clause-order
  (let [log (atom [])]
    (is (= :info (err/try* (throw (ex-info "x" {}))
                           (catch ExceptionInfo _ :info)
                           (catch :all _ :all)
                           (finally (swap! log conj :finally)))))
    (is (= [:finally] @log))))

(deftest later-clause-catches-when-earlier-class-misses
  (is (= :all (err/try* (throw (ex-info "x" {}))
                        (catch :cancelled _ :cancelled)
                        (catch :all _ :all)))))

(deftest errors-catches-ex-info
  (is (= :err (err/try* (throw (ex-info "x" {})) (catch :errors _ :err)))))

(deftest try-without-catch
  (let [log (atom [])]
    (is (= 3 (err/try* (+ 1 2) (finally (swap! log conj :f)))))
    (is (= [:f] @log))))

(deftest works-with-local-named-err
  (let [err 5]
    (is (= 5 (err/try* (throw (ex-info "x" {})) (catch :all _ err))))))

(deftest thrown-any-detects-any-throw
  (is (err/thrown-any? (throw (ex-info "x" {}))))
  (is (not (err/thrown-any? (+ 1 2)))))

(deftest cancelled-is-false-for-ordinary-errors
  (is (not (err/cancelled? (ex-info "x" {}))))
  (is (not (err/cancelled? nil))))
